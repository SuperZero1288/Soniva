use crate::model::{
    BrowseData, EngineState, HomeData, LibraryData, SearchData, Shelf, TickFrame,
};
use serde::de::DeserializeOwned;
use serde_json::{Value, json};
use std::path::PathBuf;
use std::process::Stdio;
use std::sync::Arc;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpStream;
use tokio::process::{Child, ChildStdin, Command};
use tokio::sync::Mutex;

#[derive(Debug, Clone)]
pub struct EngineClient {
    pub port: u16,
    pub token: String,
}

#[derive(Debug, Clone)]
pub enum EngineEvent {
    Connected(EngineClient),
    State(Box<EngineState>),
    Tick(TickFrame),
    Status(String),
    Error(String),
}

/// Holds the spawned headless JVM child process & open stdin pipe so the engine terminates cleanly with the UI.
pub struct EngineProcessGuard {
    _child: Child,
    _stdin: Option<ChildStdin>,
}

impl EngineClient {
    pub async fn get_json<T: DeserializeOwned>(&self, path: &str) -> Result<T, String> {
        let (_, body) = self.http_request("GET", path, None).await?;
        serde_json::from_slice(&body).map_err(|e| format!("JSON decode {path}: {e}"))
    }

    pub async fn post_action(&self, body: Value) -> Result<Value, String> {
        let payload = serde_json::to_vec(&body).map_err(|e| e.to_string())?;
        let (_, resp) = self.http_request("POST", "/api/action", Some(&payload)).await?;
        serde_json::from_slice(&resp).map_err(|e| format!("Action decode: {e}"))
    }

    pub async fn get_art_bytes(&self, url: &str, size: u32, want_seed: bool) -> Result<Vec<u8>, String> {
        let mut path = format!("/api/art?url={}&size={size}", url_encode(url));
        if want_seed {
            path.push_str("&seed=1");
        }
        let (status, body) = self.http_request("GET", &path, None).await?;
        if status != 200 {
            return Err(format!("art HTTP {status}"));
        }
        Ok(body)
    }

    pub async fn get_home(&self, mood_params: Option<&str>) -> Result<HomeData, String> {
        let path = match mood_params {
            Some(p) if !p.is_empty() => format!("/api/home?mood={}", url_encode(p)),
            _ => "/api/home".to_string(),
        };
        self.get_json(&path).await
    }

    pub async fn get_search(&self, query: &str) -> Result<SearchData, String> {
        self.get_json(&format!("/api/search?q={}", url_encode(query))).await
    }

    pub async fn get_suggest(&self, query: &str) -> Result<Vec<String>, String> {
        let v: Value = self.get_json(&format!("/api/suggest?q={}", url_encode(query))).await?;
        Ok(v["suggestions"]
            .as_array()
            .map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
            .unwrap_or_default())
    }

    pub async fn get_browse(&self, id: &str, params: Option<&str>) -> Result<BrowseData, String> {
        let mut path = format!("/api/browse?id={}", url_encode(id));
        if let Some(p) = params {
            if !p.is_empty() {
                path.push_str("&params=");
                path.push_str(&url_encode(p));
            }
        }
        self.get_json(&path).await
    }

    pub async fn get_related(&self, id: &str) -> Result<Vec<Shelf>, String> {
        #[derive(serde::Deserialize)]
        struct RelWrap {
            #[serde(default)]
            shelves: Vec<Shelf>,
        }
        let w: RelWrap = self.get_json(&format!("/api/related?id={}", url_encode(id))).await?;
        Ok(w.shelves)
    }

    pub async fn get_library(&self) -> Result<LibraryData, String> {
        self.get_json("/api/library").await
    }

    pub async fn set_prefs(&self, prefs: Value) -> Result<Value, String> {
        self.post_action(json!({ "cmd": "set_prefs", "prefs": prefs })).await
    }

    async fn http_request(&self, method: &str, path: &str, body: Option<&[u8]>) -> Result<(u16, Vec<u8>), String> {
        let mut stream = TcpStream::connect(("127.0.0.1", self.port))
            .await
            .map_err(|e| format!("engine connect: {e}"))?;
        let mut req = format!(
            "{method} {path} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nX-Soniva-Token: {}\r\nConnection: close\r\n",
            self.port, self.token
        );
        if let Some(b) = body {
            req.push_str(&format!(
                "Content-Type: application/json\r\nContent-Length: {}\r\n\r\n",
                b.len()
            ));
            stream.write_all(req.as_bytes()).await.map_err(|e| e.to_string())?;
            stream.write_all(b).await.map_err(|e| e.to_string())?;
        } else {
            req.push_str("\r\n");
            stream.write_all(req.as_bytes()).await.map_err(|e| e.to_string())?;
        }
        stream.flush().await.map_err(|e| e.to_string())?;

        let mut raw = Vec::with_capacity(4096);
        stream.read_to_end(&mut raw).await.map_err(|e| e.to_string())?;
        parse_http_response(&raw)
    }
}

pub fn parse_http_response(raw: &[u8]) -> Result<(u16, Vec<u8>), String> {
    let sep = raw
        .windows(4)
        .position(|w| w == b"\r\n\r\n")
        .ok_or_else(|| "Malformed HTTP response".to_string())?;
    let head = std::str::from_utf8(&raw[..sep]).map_err(|e| e.to_string())?;
    let mut lines = head.lines();
    let status_line = lines.next().unwrap_or_default();
    let status: u16 = status_line
        .split_whitespace()
        .nth(1)
        .and_then(|s| s.parse().ok())
        .unwrap_or(500);

    let mut is_chunked = false;
    for l in lines {
        if let Some((k, v)) = l.split_once(':') {
            if k.trim().eq_ignore_ascii_case("transfer-encoding")
                && v.to_ascii_lowercase().contains("chunked")
            {
                is_chunked = true;
            }
        }
    }
    let body_raw = &raw[sep + 4..];
    if is_chunked {
        Ok((status, decode_chunked(body_raw)?))
    } else {
        Ok((status, body_raw.to_vec()))
    }
}

pub fn decode_chunked(mut data: &[u8]) -> Result<Vec<u8>, String> {
    let mut out = Vec::with_capacity(data.len());
    loop {
        let Some(pos) = data.windows(2).position(|w| w == b"\r\n") else {
            break;
        };
        let sz_str = std::str::from_utf8(&data[..pos]).unwrap_or("0").split(';').next().unwrap_or("0").trim();
        let sz = usize::from_str_radix(sz_str, 16).map_err(|e| format!("chunk size: {e}"))?;
        data = &data[pos + 2..];
        if sz == 0 {
            break;
        }
        if data.len() < sz {
            out.extend_from_slice(data);
            break;
        }
        out.extend_from_slice(&data[..sz]);
        data = &data[sz..];
        if data.starts_with(b"\r\n") {
            data = &data[2..];
        }
    }
    Ok(out)
}

pub fn url_encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 8);
    for &b in s.as_bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => out.push(b as char),
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

/// Locates and spawns the headless JVM `:desktop` engine (`app.soniva.desktop.EngineMainKt`).
pub async fn spawn_engine_and_connect() -> Result<(EngineClient, Option<EngineProcessGuard>), String> {
    if let (Ok(p), Ok(tok)) = (std::env::var("SONIVA_ENGINE_PORT"), std::env::var("SONIVA_ENGINE_TOKEN")) {
        if let Ok(port) = p.parse::<u16>() {
            return Ok((EngineClient { port, token: tok }, None));
        }
    }

    let (java_bin, classpath) = locate_engine_runtime()?;
    let mut cmd = Command::new(&java_bin);
    cmd.arg("-Djava.awt.headless=true")
        .arg("-Xms48m")
        .arg("-Xmx256m")
        .arg("-XX:+UseG1GC")
        .arg("-cp")
        .arg(&classpath)
        .arg("app.soniva.desktop.EngineMainKt")
        .arg("--port")
        .arg("0")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::inherit())
        .kill_on_drop(true);

    #[cfg(target_os = "windows")]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }

    let mut child = cmd
        .spawn()
        .map_err(|e| format!("Failed to launch Soniva Engine ({java_bin:?}): {e}"))?;
    let stdin = child.stdin.take();
    let stdout = child.stdout.take().ok_or_else(|| "Engine stdout unavailable".to_string())?;
    let mut lines = BufReader::new(stdout).lines();

    let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(15);
    loop {
        let next = tokio::time::timeout_at(deadline, lines.next_line())
            .await
            .map_err(|_| "Timed out waiting for Soniva Engine handshake".to_string())?
            .map_err(|e| format!("Engine stdout read error: {e}"))?;
        let Some(line) = next else {
            return Err("Soniva Engine exited before ready handshake".to_string());
        };
        if let Some(json_str) = line.strip_prefix("SONIVA_ENGINE_READY ") {
            let v: Value = serde_json::from_str(json_str).map_err(|e| format!("Bad handshake: {e}"))?;
            let port = v["port"].as_u64().ok_or("Missing engine port")? as u16;
            let token = v["token"].as_str().ok_or("Missing engine token")?.to_string();
            // Keep draining stdout in background so the pipe never blocks
            tokio::spawn(async move {
                let mut l = lines;
                while let Ok(Some(_)) = l.next_line().await {}
            });
            return Ok((
                EngineClient { port, token },
                Some(EngineProcessGuard { _child: child, _stdin: stdin }),
            ));
        }
    }
}

fn locate_engine_runtime() -> Result<(PathBuf, String), String> {
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    let exe_dir = exe.parent().unwrap_or_else(|| std::path::Path::new("."));
    let sep = if cfg!(target_os = "windows") { ";" } else { ":" };
    let java_name = if cfg!(target_os = "windows") { "java.exe" } else { "java" };

    // 0) Explicit env overrides (packaging / testing)
    let mut jar_dir: Option<PathBuf> = std::env::var("SONIVA_ENGINE_DIR")
        .ok()
        .map(PathBuf::from)
        .filter(|d| d.is_dir() && has_jar_files(d));

    // 1) Packaged & dev layouts across Windows / Arch Linux (/usr/lib/soniva) / macOS (.app/Contents/Resources)
    let candidate_roots = [
        exe_dir.to_path_buf(),
        exe_dir.join(".."),
        exe_dir.join("../.."),
        exe_dir.join("../../.."),
        std::env::current_dir().unwrap_or_default(),
        PathBuf::from("/usr/lib/soniva"),
        PathBuf::from("/usr/local/lib/soniva"),
    ];

    if jar_dir.is_none() {
        for root in &candidate_roots {
            for sub in [
                "engine",
                "lib/soniva/engine",
                "Resources/engine",
                "app",
                "build/engine-libs",
                "build/jpackage-input",
                "desktop/build/engine-libs",
                "desktop/build/jpackage-input",
            ] {
                let d = root.join(sub);
                if d.is_dir() && has_jar_files(&d) {
                    jar_dir = Some(d);
                    break;
                }
            }
            if jar_dir.is_some() {
                break;
            }
        }
    }

    let jar_dir = jar_dir.ok_or_else(|| {
        "Soniva headless engine JARs not found (run :desktop:prepareEngineLibs or package installer)".to_string()
    })?;

    let mut jars = Vec::new();
    if let Ok(rd) = std::fs::read_dir(&jar_dir) {
        for ent in rd.flatten() {
            let p = ent.path();
            if p.extension().and_then(|e| e.to_str()) == Some("jar") {
                jars.push(p.to_string_lossy().to_string());
            }
        }
    }
    if jars.is_empty() {
        return Err(format!("No .jar files inside {}", jar_dir.display()));
    }
    let classpath = jars.join(sep);

    // Find explicit override, bundled jlink runtime, JAVA_HOME, or system PATH `java`
    if let Ok(jb) = std::env::var("SONIVA_JAVA_BIN") {
        let cand = PathBuf::from(jb);
        if cand.is_file() {
            return Ok((cand, classpath));
        }
    }
    for root in &candidate_roots {
        for sub in ["runtime/bin", "Resources/runtime/bin", "lib/soniva/runtime/bin", "jre/bin"] {
            let cand = root.join(sub).join(java_name);
            if cand.is_file() {
                return Ok((cand, classpath));
            }
        }
    }
    if let Ok(jh) = std::env::var("JAVA_HOME") {
        let cand = PathBuf::from(jh).join("bin").join(java_name);
        if cand.is_file() {
            return Ok((cand, classpath));
        }
    }
    Ok((PathBuf::from(java_name), classpath))
}

fn has_jar_files(dir: &std::path::Path) -> bool {
    std::fs::read_dir(dir)
        .ok()
        .map(|mut rd| rd.any(|e| e.ok().and_then(|x| x.path().extension().map(|ext| ext == "jar")).unwrap_or(false)))
        .unwrap_or(false)
}

/// Persistent iced Subscription: spawns headless engine once, then streams 60Hz ticks & state updates over SSE.
pub fn engine_subscription() -> iced::Subscription<EngineEvent> {
    iced::Subscription::run(|| {
        iced::stream::channel(128, async |mut tx: futures::channel::mpsc::Sender<EngineEvent>| {
            use futures::SinkExt;
            let _ = tx.send(EngineEvent::Status("エンジン起動中…".to_string())).await;
            let guard_slot: Arc<Mutex<Option<EngineProcessGuard>>> = Arc::new(Mutex::new(None));

            let client = match spawn_engine_and_connect().await {
                Ok((c, guard)) => {
                    *guard_slot.lock().await = guard;
                    c
                }
                Err(e) => {
                    let _ = tx.send(EngineEvent::Error(e)).await;
                    std::future::pending::<()>().await;
                    return;
                }
            };
            let _ = tx.send(EngineEvent::Connected(client.clone())).await;

            // Connect to SSE stream with automatic local reconnect
            loop {
                if let Err(e) = run_sse_loop(&client, &mut tx).await {
                    let _ = tx.send(EngineEvent::Status(format!("再接続中: {e}"))).await;
                    tokio::time::sleep(std::time::Duration::from_millis(600)).await;
                }
            }
        })
    })
}

async fn run_sse_loop(
    client: &EngineClient,
    tx: &mut futures::channel::mpsc::Sender<EngineEvent>,
) -> Result<(), String> {
    let mut stream = TcpStream::connect(("127.0.0.1", client.port))
        .await
        .map_err(|e| e.to_string())?;
    let req = format!(
        "GET /api/stream HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nX-Soniva-Token: {}\r\nAccept: text/event-stream\r\nConnection: keep-alive\r\n\r\n",
        client.port, client.token
    );
    stream.write_all(req.as_bytes()).await.map_err(|e| e.to_string())?;
    stream.flush().await.map_err(|e| e.to_string())?;

    let mut reader = BufReader::new(stream);
    let mut header_line = String::new();
    let mut is_chunked = false;
    loop {
        header_line.clear();
        let n = reader.read_line(&mut header_line).await.map_err(|e| e.to_string())?;
        if n == 0 {
            return Err("SSE closed before headers".into());
        }
        let trimmed = header_line.trim();
        if trimmed.is_empty() {
            break;
        }
        if trimmed.to_ascii_lowercase().starts_with("transfer-encoding:")
            && trimmed.to_ascii_lowercase().contains("chunked")
        {
            is_chunked = true;
        }
    }

    let mut ev_name = String::new();
    let mut ev_data = String::new();
    let mut line_buf = String::new();

    // Properly de-chunk HTTP/1.1 Transfer-Encoding: chunked SSE frames so large state JSONs split across chunks never corrupt.
    if is_chunked {
        let mut sz_line = String::new();
        loop {
            sz_line.clear();
            let n = reader.read_line(&mut sz_line).await.map_err(|e| e.to_string())?;
            if n == 0 {
                return Err("SSE chunked EOF".into());
            }
            let sz_hex = sz_line.trim().split(';').next().unwrap_or("").trim();
            if sz_hex.is_empty() {
                continue;
            }
            let chunk_len = usize::from_str_radix(sz_hex, 16)
                .map_err(|e| format!("SSE chunk size '{sz_hex}': {e}"))?;
            if chunk_len == 0 {
                return Err("SSE chunked end".into());
            }
            let mut chunk = vec![0u8; chunk_len];
            reader.read_exact(&mut chunk).await.map_err(|e| e.to_string())?;
            // Consume trailing CRLF after chunk payload
            let mut crlf = [0u8; 2];
            let _ = reader.read_exact(&mut crlf).await;
            let text = String::from_utf8_lossy(&chunk);
            line_buf.push_str(&text);
            while let Some(nl) = line_buf.find('\n') {
                let raw_line = line_buf[..nl].trim_end_matches('\r').to_string();
                line_buf.drain(..=nl);
                dispatch_sse_line(&raw_line, &mut ev_name, &mut ev_data, tx).await;
            }
        }
    } else {
        let mut line = String::new();
        loop {
            line.clear();
            let n = reader.read_line(&mut line).await.map_err(|e| e.to_string())?;
            if n == 0 {
                return Err("SSE EOF".into());
            }
            let t = line.trim_end_matches(['\r', '\n']);
            dispatch_sse_line(t, &mut ev_name, &mut ev_data, tx).await;
        }
    }
}

async fn dispatch_sse_line(
    t: &str,
    ev_name: &mut String,
    ev_data: &mut String,
    tx: &mut futures::channel::mpsc::Sender<EngineEvent>,
) {
    use futures::SinkExt;
    if let Some(ev) = t.strip_prefix("event:") {
        *ev_name = ev.trim().to_string();
    } else if let Some(d) = t.strip_prefix("data:") {
        if !ev_data.is_empty() {
            ev_data.push('\n');
        }
        ev_data.push_str(d.trim());
    } else if t.is_empty() && !ev_data.is_empty() {
        match ev_name.as_str() {
            "state" => {
                if let Ok(st) = serde_json::from_str::<EngineState>(ev_data) {
                    let _ = tx.send(EngineEvent::State(Box::new(st))).await;
                }
            }
            "tick" => {
                if let Ok(tk) = serde_json::from_str::<TickFrame>(ev_data) {
                    let _ = tx.send(EngineEvent::Tick(tk)).await;
                }
            }
            _ => {}
        }
        ev_name.clear();
        ev_data.clear();
    }
}
