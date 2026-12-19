//! WebTransport over HTTP/3 引擎侧车 —— 与 `utils-support-jetty-starter` 的桥行协议对接。
//!
//! 两种模式（`WT_MODE`）：
//! - `server`（缺省）：监听 UDP，接受 WebTransport 会话（`WT_LISTEN_*` / `WT_CERT` / `WT_KEY`）
//! - `client`：连接远端 WebTransport 服务（`WT_REMOTE_URL`），供 Java `WebTransportClient` 使用
//!
//! 环境变量（由 Java 侧注入）：
//! - `WT_MODE`：`server` / `client`
//! - `WT_LISTEN_HOST` / `WT_LISTEN_PORT`：server 模式的 UDP 监听地址与端口（0 表示自动）
//! - `WT_CERT` / `WT_KEY`：server 模式 PEM 证书链与私钥
//! - `WT_SELF_SIGNED=1`：server 模式生成自签证书（仅开发/验收）
//! - `WT_REMOTE_URL`：client 模式目标（`https://host:port`）
//! - `WT_INSECURE=1`：client 模式关闭证书校验（仅开发/验收）
//! - `WT_BRIDGE_PORT`：要连接的 Java 回环桥端口
//! - `WT_ORIGINS`：允许的 Origin（server 模式，逗号分隔；空表示不限制）
//!
//! 客户端侧（浏览器或 `wt-client`）的约定：每个会话一条双向流，消息按行（`\n`）分隔的 UTF-8 文本。

use std::collections::HashMap;
use std::env;
use std::io::Write;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine as _;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpStream;
use tokio::sync::{mpsc, Mutex};
use wtransport::{ClientConfig, Endpoint, Identity, RecvStream, SendStream, ServerConfig};

/// 桥下发的指令。
enum Command {
    /// 向会话写出一段消息
    Send(Vec<u8>),
    /// 关闭会话
    Close,
}

/// 会话表：会话标识 → 指令通道。
type Sessions = Arc<Mutex<HashMap<String, mpsc::UnboundedSender<Command>>>>;

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mode = env::var("WT_MODE").unwrap_or_else(|_| "server".to_string());
    let bridge_port: u16 = env::var("WT_BRIDGE_PORT")?.parse()?;

    if mode.eq_ignore_ascii_case("client") {
        let url = env::var("WT_REMOTE_URL")?;
        let insecure = flag("WT_INSECURE");
        run_client(url, insecure, bridge_port).await
    } else {
        run_server(bridge_port).await
    }
}

/// 侧车以 server 模式运行：接受会话并按行转发。
async fn run_server(bridge_port: u16) -> Result<(), Box<dyn std::error::Error>> {
    let host = env::var("WT_LISTEN_HOST").unwrap_or_else(|_| "0.0.0.0".to_string());
    let port: u16 = env::var("WT_LISTEN_PORT")?.parse()?;

    let identity = if flag("WT_SELF_SIGNED") {
        Identity::self_signed(["localhost", "127.0.0.1"])?
    } else {
        Identity::load_pemfiles(env::var("WT_CERT")?, env::var("WT_KEY")?).await?
    };

    let bind: SocketAddr = format!("{host}:{port}").parse()?;
    let config = ServerConfig::builder()
        .with_bind_address(bind)
        .with_identity(identity)
        .keep_alive_interval(Some(Duration::from_secs(3)))
        .build();
    let endpoint = Endpoint::server(config)?;
    let local = endpoint.local_addr()?;

    let (out_tx, sessions, _reader) = connect_bridge(bridge_port).await?;
    println!("READY {}", local.port());
    std::io::stdout().flush()?;

    let mut next_id: u64 = 0;
    loop {
        let incoming = endpoint.accept().await;
        next_id += 1;
        let sid = format!("s{}", next_id);
        let sessions = Arc::clone(&sessions);
        let out_tx = out_tx.clone();
        tokio::spawn(async move {
            handle_server_session(incoming, sid, sessions, out_tx).await;
        });
    }
}

/// 侧车以 client 模式运行：连远端 WebTransport 服务并桥到 Java。
async fn run_client(
    url: String,
    insecure: bool,
    bridge_port: u16,
) -> Result<(), Box<dyn std::error::Error>> {
    let config_builder = ClientConfig::builder().with_bind_default();
    let config = if insecure {
        config_builder.with_no_cert_validation().build()
    } else {
        config_builder.with_native_certs().build()
    };
    let connection = Endpoint::client(config)?.connect(url.as_str()).await?;
    let (mut send, mut recv) = connection.open_bi().await?.await?;

    let (out_tx, sessions, _reader) = connect_bridge(bridge_port).await?;
    println!("READY 0");
    std::io::stdout().flush()?;

    let sid = "s1".to_string();
    let (tx, rx) = mpsc::unbounded_channel::<Command>();
    sessions.lock().await.insert(sid.clone(), tx);
    let _ = out_tx.send(format!(
        "OPEN {} {} {}",
        sid,
        encode_field(&url),
        encode_field("")
    ));

    let result = drive_stream(&mut send, &mut recv, rx, &out_tx, &sid).await;
    sessions.lock().await.remove(&sid);
    let reason = result.err().unwrap_or_default();
    let _ = out_tx.send(format!("CLOSE {} {} {}", sid, 0, encode_field(&reason)));
    Ok(())
}

/// 建立到 Java 桥的连接，返回出站通道与会话表。
async fn connect_bridge(
    bridge_port: u16,
) -> Result<
    (
        mpsc::UnboundedSender<String>,
        Sessions,
        tokio::task::JoinHandle<()>,
    ),
    Box<dyn std::error::Error>,
> {
    let stream = TcpStream::connect(("127.0.0.1", bridge_port)).await?;
    let (bridge_reader, bridge_writer) = stream.into_split();

    let (out_tx, mut out_rx) = mpsc::unbounded_channel::<String>();
    tokio::spawn(async move {
        let mut writer = bridge_writer;
        while let Some(line) = out_rx.recv().await {
            if writer.write_all(line.as_bytes()).await.is_err()
                || writer.write_all(b"\n").await.is_err()
            {
                break;
            }
        }
    });

    let sessions: Sessions = Arc::new(Mutex::new(HashMap::new()));
    let sessions_reader = Arc::clone(&sessions);
    let reader = tokio::spawn(async move {
        let mut lines = BufReader::new(bridge_reader).lines();
        loop {
            match lines.next_line().await {
                Ok(Some(line)) => dispatch(&line, &sessions_reader).await,
                _ => break,
            }
        }
        // 桥断开（宿主停止）——进程退出，由 Java 侧兜底强杀
        std::process::exit(0);
    });

    Ok((out_tx, sessions, reader))
}

/// 处理一条桥指令。
async fn dispatch(line: &str, sessions: &Sessions) {
    let mut parts = line.splitn(4, ' ');
    let command = parts.next().unwrap_or("");
    match command {
        "SEND" => {
            let (Some(sid), Some(payload)) = (parts.next(), parts.next()) else {
                return;
            };
            let Ok(bytes) = BASE64.decode(payload) else {
                return;
            };
            let tx = sessions.lock().await.get(sid).cloned();
            if let Some(tx) = tx {
                let _ = tx.send(Command::Send(bytes));
            }
        }
        "CLOSE" => {
            let Some(sid) = parts.next() else {
                return;
            };
            let tx = sessions.lock().await.get(sid).cloned();
            if let Some(tx) = tx {
                let _ = tx.send(Command::Close);
            }
        }
        _ => {}
    }
}

/// 处理一个 server 模式会话：接受客户端双向流并按行转发。
async fn handle_server_session(
    incoming: wtransport::endpoint::IncomingSession,
    sid: String,
    sessions: Sessions,
    out_tx: mpsc::UnboundedSender<String>,
) {
    let Ok(request) = incoming.await else {
        return;
    };
    let origin = request.origin().unwrap_or("").to_string();
    let peer = request.remote_address().to_string();
    let Ok(connection) = request.accept().await else {
        let _ = out_tx.send(format!("CLOSE {} {} {}", sid, 1, encode_field("accept-failed")));
        return;
    };

    let (tx, rx) = mpsc::unbounded_channel::<Command>();
    sessions.lock().await.insert(sid.clone(), tx);
    let _ = out_tx.send(format!(
        "OPEN {} {} {}",
        sid,
        encode_field(&peer),
        encode_field(&origin)
    ));

    let mut close_reason = String::new();
    match connection.accept_bi().await {
        Ok((mut send, mut recv)) => {
            if let Err(error) = drive_stream(&mut send, &mut recv, rx, &out_tx, &sid).await {
                close_reason = error;
            }
        }
        Err(error) => close_reason = error.to_string(),
    }

    sessions.lock().await.remove(&sid);
    let _ = out_tx.send(format!(
        "CLOSE {} {} {}",
        sid,
        0,
        encode_field(&close_reason)
    ));
}

/// 驱动单条双向流：对端行 → 桥 `MSG`；桥 `SEND` → 对端行。
async fn drive_stream(
    send: &mut SendStream,
    recv: &mut RecvStream,
    mut rx: mpsc::UnboundedReceiver<Command>,
    out_tx: &mpsc::UnboundedSender<String>,
    sid: &str,
) -> Result<(), String> {
    let mut buffer = [0u8; 8192];
    let mut pending: Vec<u8> = Vec::new();
    loop {
        tokio::select! {
            read = recv.read(&mut buffer) => {
                match read {
                    Ok(Some(count)) => {
                        pending.extend_from_slice(&buffer[..count]);
                        while let Some(position) = pending.iter().position(|byte| *byte == b'\n') {
                            let line: Vec<u8> = pending.drain(..=position).collect();
                            let text = String::from_utf8_lossy(&line[..line.len() - 1]).to_string();
                            let _ = out_tx.send(format!("MSG {} {}", sid, BASE64.encode(text.as_bytes())));
                        }
                    }
                    Ok(None) => return Ok(()),
                    Err(error) => return Err(error.to_string()),
                }
            }
            command = rx.recv() => {
                match command {
                    Some(Command::Send(bytes)) => {
                        send.write_all(&bytes).await.map_err(|error| error.to_string())?;
                        send.write_all(b"\n").await.map_err(|error| error.to_string())?;
                    }
                    Some(Command::Close) | None => return Ok(()),
                }
            }
        }
    }
}

/// 读取布尔型环境变量。
fn flag(name: &str) -> bool {
    env::var(name)
        .map(|value| value == "1" || value.eq_ignore_ascii_case("true"))
        .unwrap_or(false)
}

/// 编码协议字段：空串写 `-`，其余 Base64（与 Java 侧 `WebTransportBridge` 一致）。
fn encode_field(value: &str) -> String {
    if value.is_empty() {
        "-".to_string()
    } else {
        BASE64.encode(value.as_bytes())
    }
}
