//! 验收用 WebTransport 客户端：连接引擎、开一条双向流、发 `ping` 并打印回包。
//!
//! 用法：`wt-client https://127.0.0.1:14433`
//! 关闭证书校验（仅用于自签证书的本地验收）。

use std::env;

use tokio::io::AsyncWriteExt;
use wtransport::{ClientConfig, Endpoint};

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    let url = env::args()
        .nth(1)
        .ok_or("usage: wt-client <https://host:port>")?;
    let config = ClientConfig::builder()
        .with_bind_default()
        .with_no_cert_validation()
        .build();
    let connection = Endpoint::client(config)?.connect(url).await?;
    let (mut send, mut recv) = connection.open_bi().await?.await?;
    send.write_all(b"ping\n").await?;
    let mut buffer = [0u8; 1024];
    match recv.read(&mut buffer).await? {
        Some(count) => println!("{}", String::from_utf8_lossy(&buffer[..count]).trim_end()),
        None => println!(),
    }
    Ok(())
}
