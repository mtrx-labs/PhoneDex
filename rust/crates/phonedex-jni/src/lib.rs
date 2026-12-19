use async_trait::async_trait;
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JClass, JObject, JString, JValue};
use jni::refs::Global;
use jni::sys::{jboolean, jlong};
use jni::{jni_sig, jni_str, Env, EnvUnowned, JavaVM};
use parking_lot::Mutex;
use phonedex_core::action_engine::{HostActionResult, HostCommand};
use phonedex_core::agent::PhoneDexAgent;
use phonedex_core::policy::SecurityPolicyConfig;
use phonedex_core::screen_model::RawScreenSnapshot;
use phonedex_core::session::AgentSessionState;
use phonedex_core::task_engine::HostBridge;
use phonedex_core::tool_registry::gemini_function_declarations;
use phonedex_core::{PhoneDexError, Result};
use std::collections::HashMap;
use std::sync::Arc;
use tokio::runtime::Runtime;
use tokio::sync::oneshot;

struct JniHostBridge {
    jvm: JavaVM,
    callback: Global<JObject<'static>>,
    pending_host_calls: Mutex<HashMap<String, oneshot::Sender<HostActionResult>>>,
}

impl JniHostBridge {
    fn new(jvm: JavaVM, callback: Global<JObject<'static>>) -> Self {
        Self {
            jvm,
            callback,
            pending_host_calls: Mutex::new(HashMap::new()),
        }
    }

    fn complete_host_call(&self, action_id: &str, result: HostActionResult) {
        if let Some(tx) = self.pending_host_calls.lock().remove(action_id) {
            let _ = tx.send(result);
        }
    }

    fn invoke_callback_str(
        &self,
        method_name: &jni::strings::JNIStr,
        arg1: &str,
        arg2: Option<&str>,
    ) {
        let res: std::result::Result<(), jni::errors::Error> =
            self.jvm.attach_current_thread(|env: &mut Env| {
                let s1 = JString::from_str(env, arg1)?;
                if let Some(second) = arg2 {
                    let s2 = JString::from_str(env, second)?;
                    env.call_method(
                        &self.callback,
                        method_name,
                        jni_sig!((a: JString, b: JString) -> void),
                        &[JValue::Object(&s1), JValue::Object(&s2)],
                    )?;
                } else {
                    env.call_method(
                        &self.callback,
                        method_name,
                        jni_sig!((a: JString) -> void),
                        &[JValue::Object(&s1)],
                    )?;
                }
                Ok(())
            });
        if let Err(err) = res {
            log::error!("JNI callback error: {err:?}");
        }
    }
}

#[async_trait]
impl HostBridge for JniHostBridge {
    async fn execute_host_command(
        &self,
        action_id: &str,
        command: HostCommand,
    ) -> Result<HostActionResult> {
        let cmd_json = serde_json::to_string(&command)?;
        let (tx, rx) = oneshot::channel();
        self.pending_host_calls
            .lock()
            .insert(action_id.to_string(), tx);

        self.invoke_callback_str(jni_str!("onHostCommand"), action_id, Some(&cmd_json));

        match tokio::time::timeout(std::time::Duration::from_secs(20), rx).await {
            Ok(Ok(res)) => Ok(res),
            Ok(Err(_)) => Err(PhoneDexError::BridgeError("Host callback dropped".into())),
            Err(_) => {
                self.pending_host_calls.lock().remove(action_id);
                Err(PhoneDexError::BridgeError("Host command timed out".into()))
            }
        }
    }
}

struct AgentHandle {
    runtime: Runtime,
    agent: Arc<PhoneDexAgent>,
    host: Arc<JniHostBridge>,
}

fn handle_from_ptr<'a>(ptr: jlong) -> Option<&'a AgentHandle> {
    if ptr == 0 {
        None
    } else {
        Some(unsafe { &*(ptr as *const AgentHandle) })
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeCreate<'caller>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    callback: JObject<'caller>,
) -> jlong {
    #[cfg(target_os = "android")]
    {
        android_logger::init_once(
            android_logger::Config::default()
                .with_max_level(log::LevelFilter::Info)
                .with_tag("PhoneDexRust"),
        );
    }

    let outcome = unowned_env.with_env(|env| -> jni::errors::Result<jlong> {
        let jvm = env.get_java_vm()?;
        let global_cb = env.new_global_ref(&callback)?;
        let host = Arc::new(JniHostBridge::new(jvm, global_cb));
        let agent = Arc::new(PhoneDexAgent::new(host.clone()));
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .map_err(|_| jni::errors::Error::JavaException)?;

        let mut rx = agent.subscribe_events();
        let host_for_events = host.clone();
        runtime.spawn(async move {
            loop {
                match rx.recv().await {
                    Ok(ev) => {
                        if let Ok(json) = serde_json::to_string(&ev) {
                            host_for_events.invoke_callback_str(
                                jni_str!("onAgentEvent"),
                                &json,
                                None,
                            );
                        }
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Lagged(n)) => {
                        log::warn!("Agent event listener lagged by {n} events");
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                }
            }
        });

        let handle = Box::new(AgentHandle {
            runtime,
            agent,
            host,
        });
        Ok(Box::into_raw(handle) as jlong)
    });

    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeDestroy<'caller>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        if handle != 0 {
            let boxed = unsafe { Box::from_raw(handle as *mut AgentHandle) };
            boxed.agent.stop();
            drop(boxed);
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativePushScreenSnapshot<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    snapshot_json: JString<'caller>,
) -> JString<'caller> {
    let outcome = unowned_env.with_env(|env| -> jni::errors::Result<JString<'caller>> {
        let json_str: String = snapshot_json.to_string();
        let out = if let Some(h) = handle_from_ptr(handle) {
            match serde_json::from_str::<RawScreenSnapshot>(&json_str) {
                Ok(snap) => {
                    let summary = h.agent.ingest_screen_snapshot(snap);
                    serde_json::to_string(&summary).unwrap_or_else(|_| "null".into())
                }
                Err(e) => format!("{{\"error\":\"{}\"}}", e),
            }
        } else {
            "null".into()
        };
        JString::from_str(env, out)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeSubmitUserInstruction<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    instruction: JString<'caller>,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        let text: String = instruction.to_string();
        if let Some(h) = handle_from_ptr(handle) {
            h.agent.submit_user_instruction(text);
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeExecuteToolCallAsync<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    call_id: JString<'caller>,
    tool_name: JString<'caller>,
    args_json: JString<'caller>,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        let cid: String = call_id.to_string();
        let tname: String = tool_name.to_string();
        let ajson: String = args_json.to_string();
        if let Some(h) = handle_from_ptr(handle) {
            let agent = h.agent.clone();
            let host = h.host.clone();
            let args_val: serde_json::Value =
                serde_json::from_str(&ajson).unwrap_or(serde_json::Value::Null);
            h.runtime.spawn(async move {
                let resp = agent.handle_tool_call(cid.clone(), tname, args_val).await;
                if let Ok(resp_json) = serde_json::to_string(&resp) {
                    host.invoke_callback_str(jni_str!("onToolResult"), &cid, Some(&resp_json));
                }
            });
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeSubmitHostResult<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    action_id: JString<'caller>,
    result_json: JString<'caller>,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        let aid: String = action_id.to_string();
        let rjson: String = result_json.to_string();
        if let Some(h) = handle_from_ptr(handle) {
            if let Ok(res) = serde_json::from_str::<HostActionResult>(&rjson) {
                h.host.complete_host_call(&aid, res);
            }
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeRespondApproval<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    request_id: JString<'caller>,
    approved: jboolean,
) -> jboolean {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<jboolean> {
        let rid: String = request_id.to_string();
        let ok = handle_from_ptr(handle)
            .map(|h| h.agent.respond_to_approval(&rid, approved))
            .unwrap_or(false);
        Ok(ok)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeInterrupt<'caller>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    reason: JString<'caller>,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        let r: String = reason.to_string();
        if let Some(h) = handle_from_ptr(handle) {
            h.agent.interrupt(r);
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativePause<'caller>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        if let Some(h) = handle_from_ptr(handle) {
            h.agent.pause();
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeResume<'caller>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        if let Some(h) = handle_from_ptr(handle) {
            h.agent.resume();
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeStop<'caller>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        if let Some(h) = handle_from_ptr(handle) {
            h.agent.stop();
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeSetSessionState<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    state_str: JString<'caller>,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        let s: String = state_str.to_string();
        if let Some(h) = handle_from_ptr(handle) {
            let parsed = match s.as_str() {
                "idle" => AgentSessionState::Idle,
                "wake_listening" => AgentSessionState::WakeListening,
                "listening" => AgentSessionState::Listening,
                "thinking" => AgentSessionState::Thinking,
                "executing" => AgentSessionState::Executing,
                "awaiting_approval" => AgentSessionState::AwaitingApproval,
                "paused" => AgentSessionState::Paused,
                "completed" => AgentSessionState::Completed,
                "error" => AgentSessionState::Error,
                "stopped" => AgentSessionState::Stopped,
                _ => AgentSessionState::Idle,
            };
            h.agent.set_session_state(parsed);
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeRecordTranscript<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    source: JString<'caller>,
    text: JString<'caller>,
    is_final: jboolean,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        let src: String = source.to_string();
        let txt: String = text.to_string();
        if let Some(h) = handle_from_ptr(handle) {
            h.agent.record_transcript(&src, &txt, is_final);
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeUpdatePolicyConfig<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
    config_json: JString<'caller>,
) {
    let outcome = unowned_env.with_env(|_env| -> jni::errors::Result<()> {
        let json: String = config_json.to_string();
        if let Some(h) = handle_from_ptr(handle) {
            if let Ok(cfg) = serde_json::from_str::<SecurityPolicyConfig>(&json) {
                h.agent.update_policy_config(cfg);
            }
        }
        Ok(())
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeGetAuditLogJson<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle: jlong,
) -> JString<'caller> {
    let outcome = unowned_env.with_env(|env| -> jni::errors::Result<JString<'caller>> {
        let json = handle_from_ptr(handle)
            .and_then(|h| serde_json::to_string(&h.agent.audit_entries()).ok())
            .unwrap_or_else(|| "[]".into());
        JString::from_str(env, json)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_phonedex_agent_core_RustAgentBridge_nativeGetGeminiToolsJson<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
) -> JString<'caller> {
    let outcome = unowned_env.with_env(|env| -> jni::errors::Result<JString<'caller>> {
        let json =
            serde_json::to_string(&gemini_function_declarations()).unwrap_or_else(|_| "[]".into());
        JString::from_str(env, json)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}
