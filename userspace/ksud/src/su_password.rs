use crate::defs;
use anyhow::{Result, bail};
use serde_json::Value;
use std::fs;
use std::os::fd::AsRawFd;
use std::os::unix::fs::PermissionsExt;
use std::process::Stdio;
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const ADB_SHELL_UID: u32 = 2000;
const MANAGER_PACKAGE: &str = "com.woousu.wo";
const MANAGER_ACTIVITY: &str = "com.woousu.wo/me.weishu.kernelsu.ui.SuPasswordActivity";
const REQUEST_TIMEOUT: Duration = Duration::from_secs(30);
const REQUEST_POLL_INTERVAL: Duration = Duration::from_millis(100);

pub struct CallerIdentity {
    pub uid: u32,
    pub process: String,
}

impl CallerIdentity {
    fn for_uid(uid: u32) -> Self {
        Self {
            uid,
            process: String::new(),
        }
    }
}

fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

fn read_boot_id() -> String {
    fs::read_to_string("/proc/sys/kernel/random/boot_id")
        .map(|s| s.trim().to_string())
        .unwrap_or_default()
}

fn write_config_copy(path: &str, serialized: &str) {
    if fs::read_to_string(path).ok().as_deref() == Some(serialized) {
        return;
    }
    if fs::write(path, serialized).is_ok() {
        let _ = fs::set_permissions(path, fs::Permissions::from_mode(0o600));
    }
}

fn persist_config(config: &Value) {
    let Ok(serialized) = serde_json::to_string(config) else {
        return;
    };
    write_config_copy(defs::SU_PASSWORD_CONFIG_PATH, &serialized);
    write_config_copy(defs::SU_PASSWORD_BACKUP_PATH, &serialized);
    if fs::metadata(defs::SU_PASSWORD_LEGACY_PATH).is_ok() {
        let _ = fs::remove_file(defs::SU_PASSWORD_LEGACY_PATH);
    }
}

fn read_config() -> Option<Value> {
    let paths = [
        defs::SU_PASSWORD_CONFIG_PATH,
        defs::SU_PASSWORD_BACKUP_PATH,
        defs::SU_PASSWORD_LEGACY_PATH,
    ];
    let mut fallback: Option<Value> = None;
    let mut selected: Option<Value> = None;
    for path in paths {
        let Ok(content) = fs::read_to_string(path) else {
            continue;
        };
        let Ok(value) = serde_json::from_str::<Value>(&content) else {
            continue;
        };
        let enabled = value
            .get("enabled")
            .and_then(Value::as_bool)
            .unwrap_or(false);
        if enabled {
            selected = Some(value);
            break;
        }
        if fallback.is_none() {
            fallback = Some(value);
        }
    }
    let config = selected.or(fallback)?;
    // Self-heal missing/tampered copies and migrate the old visible file.
    persist_config(&config);
    Some(config)
}

/// Returns the UID of the WoouSU manager from Android's package list.
fn manager_uid_from_packages() -> Option<u32> {
    let content = fs::read_to_string("/data/system/packages.list").ok()?;
    for line in content.lines() {
        let mut fields = line.split_whitespace();
        if fields.next() == Some(MANAGER_PACKAGE) {
            return fields.next().and_then(|uid| uid.parse::<u32>().ok());
        }
    }
    None
}

fn is_exempt_uid(caller_uid: u32, manager_uid: u64) -> bool {
    caller_uid == 0
        || caller_uid == ADB_SHELL_UID
        || u64::from(caller_uid) == manager_uid
        || manager_uid_from_packages() == Some(caller_uid)
}

fn is_uid_verified_for_boot(config: &Value, caller_uid: u32, current_boot_id: &str) -> bool {
    let boot_id = config.get("boot_id").and_then(Value::as_str).unwrap_or("");
    if boot_id.is_empty() || boot_id != current_boot_id {
        return false;
    }
    config
        .get("verified_uids")
        .and_then(Value::as_array)
        .is_some_and(|uids| {
            uids.iter()
                .any(|value| value.as_u64() == Some(u64::from(caller_uid)))
        })
}

fn is_locked_for_caller(caller: &CallerIdentity) -> bool {
    let Some(config) = read_config() else {
        return false;
    };
    let enabled = config
        .get("enabled")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    if !enabled {
        return false;
    }
    let manager_uid = config
        .get("manager_uid")
        .and_then(Value::as_u64)
        .unwrap_or(0);
    if is_exempt_uid(caller.uid, manager_uid) {
        return false;
    }
    !is_uid_verified_for_boot(&config, caller.uid, &read_boot_id())
}

fn request_path() -> String {
    format!("{}su_pw_request.json", defs::WORKING_DIR)
}

fn response_path() -> String {
    format!("{}su_pw_response.json", defs::WORKING_DIR)
}

fn lock_path() -> String {
    format!("{}su_pw.lock", defs::WORKING_DIR)
}

/// Waits for the manager to verify the password/fingerprint for a pending root request.
fn request_password_unlock(caller: &CallerIdentity) -> bool {
    let Ok(lock_file) = fs::OpenOptions::new()
        .create(true)
        .read(true)
        .write(true)
        .open(lock_path())
    else {
        return false;
    };
    if unsafe { libc::flock(lock_file.as_raw_fd(), libc::LOCK_EX) } != 0 {
        return false;
    }

    // Another request may have unlocked this app while we were waiting for the lock.
    if !is_locked_for_caller(caller) {
        return true;
    }

    let nonce = format!(
        "{:x}-{:x}",
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_or(0, |d| d.as_nanos()),
        std::process::id()
    );
    let request = serde_json::json!({
        "nonce": nonce,
        "uid": caller.uid,
        "pid": std::process::id(),
        "time": now_unix(),
        "process": caller.process,
    });
    let _ = fs::remove_file(response_path());
    if fs::write(request_path(), request.to_string()).is_err() {
        return false;
    }

    let launched = std::process::Command::new("am")
        .args([
            "start",
            "--user",
            "0",
            "-f",
            "0x10000000",
            "-n",
            MANAGER_ACTIVITY,
            "--es",
            "nonce",
            &nonce,
        ])
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map(|status| status.success())
        .unwrap_or(false);
    if !launched {
        let _ = fs::remove_file(request_path());
        return false;
    }

    let deadline = SystemTime::now() + REQUEST_TIMEOUT;
    let mut allowed = false;
    while SystemTime::now() < deadline {
        if let Ok(content) = fs::read_to_string(response_path())
            && let Ok(response) = serde_json::from_str::<Value>(&content)
        {
            let response_nonce = response.get("nonce").and_then(Value::as_str).unwrap_or("");
            if response_nonce == nonce {
                allowed = response
                    .get("allowed")
                    .and_then(Value::as_bool)
                    .unwrap_or(false);
                break;
            }
        }
        thread::sleep(REQUEST_POLL_INTERVAL);
    }

    let _ = fs::remove_file(request_path());
    let _ = fs::remove_file(response_path());
    allowed && !is_locked_for_caller(caller)
}

/// Blocks `su` / root escalation while password protection is enabled and the app
/// has not been verified during the current boot. When blocked, asks the manager to
/// show the per-app password/fingerprint prompt and waits for its verdict.
pub fn ensure_unlocked_for_caller(caller: &CallerIdentity) -> Result<()> {
    if !is_locked_for_caller(caller) {
        return Ok(());
    }
    if request_password_unlock(caller) {
        return Ok(());
    }
    bail!("WoouSU: root access is locked. Verify this app in the WoouSU manager.");
}

/// Blocks callers whose UID is available before the root profile has been applied.
pub fn ensure_unlocked(caller_uid: u32) -> Result<()> {
    ensure_unlocked_for_caller(&CallerIdentity::for_uid(caller_uid))
}

/// Resolves the original calling UID/process after the kernel has already applied the root profile.
pub fn resolve_caller_identity() -> CallerIdentity {
    let current_uid = rustix::process::getuid().as_raw();
    if current_uid != 0 {
        return CallerIdentity {
            uid: current_uid,
            process: read_process_name(std::process::id()),
        };
    }
    caller_identity_from_proc_tree().unwrap_or(CallerIdentity {
        uid: 0,
        process: String::new(),
    })
}

fn read_process_name(pid: u32) -> String {
    if let Ok(cmdline) = fs::read_to_string(format!("/proc/{pid}/cmdline")) {
        let name = cmdline.split('\0').next().unwrap_or("").trim();
        if !name.is_empty() {
            return name.to_string();
        }
    }
    fs::read_to_string(format!("/proc/{pid}/comm"))
        .map(|s| s.trim().to_string())
        .unwrap_or_default()
}

fn caller_identity_from_proc_tree() -> Option<CallerIdentity> {
    let mut pid = std::process::id();
    for _ in 0..8 {
        let status = fs::read_to_string(format!("/proc/{pid}/status")).ok()?;
        let mut uid: Option<u32> = None;
        let mut ppid: Option<u32> = None;
        for line in status.lines() {
            if let Some(rest) = line.strip_prefix("Uid:") {
                uid = rest
                    .split_whitespace()
                    .next()
                    .and_then(|value| value.parse::<u32>().ok());
            } else if let Some(rest) = line.strip_prefix("PPid:") {
                ppid = rest.trim().parse::<u32>().ok();
            }
        }
        if let Some(uid) = uid
            && uid != 0
        {
            return Some(CallerIdentity {
                uid,
                process: read_process_name(pid),
            });
        }
        match ppid {
            Some(parent) if parent > 1 => pid = parent,
            _ => break,
        }
    }
    None
}
