# utils-support-common-starter · 依赖关系

> 由 `pom.xml` 的 `<dependencies>` 自动抽取（2026-12-18）。内部 = 同仓模块；外部基础 = 其它两仓的 starter；第三方按 groupId 归并。

```mermaid
graph LR
  CUR["utils-support-common"]
  CUR --> DOWN0["utils-support-acme"]
  CUR --> DOWN1["utils-support-affinity"]
  CUR --> DOWN2["utils-support-alibaba"]
  CUR --> DOWN3["utils-support-apollo"]
  CUR --> DOWN4["utils-support-armeria"]
  CUR --> DOWN5["utils-support-asm"]
  CUR --> DOWN6["utils-support-aspose"]
  CUR --> DOWN7["utils-support-ast"]
  CUR --> DOWN8["utils-support-asynctask"]
  CUR --> DOWN9["utils-support-baidu"]
  CUR --> DOWN10["utils-support-calcite"]
  CUR --> DOWN11["utils-support-captcha"]
  CUR --> DOWN12["utils-support-cdp"]
  CUR --> DOWN13["utils-support-chronicle"]
  CUR --> DOWN14["utils-support-claude"]
  CUR --> DOWN15["utils-support-cloudflare"]
  CUR --> DOWN16["utils-support-cloudflared"]
  CUR --> DOWN17["utils-support-crawler"]
  CUR --> DOWN18["utils-support-crypto"]
  CUR --> DOWN19["utils-support-datalake-query"]
  CUR --> DOWN20["utils-support-datalake-sink-bacnet"]
  CUR --> DOWN21["utils-support-datalake-sink-dnp3"]
  CUR --> DOWN22["utils-support-datalake-sink-modbus"]
  CUR --> DOWN23["utils-support-datalake-sink-opcua"]
  CUR --> DOWN24["utils-support-datalake-sink-rfid"]
  CUR --> DOWN25["utils-support-datalake-sink-s7"]
  CUR --> DOWN26["utils-support-datalake-sink"]
  CUR --> DOWN27["utils-support-datalake"]
  CUR --> DOWN28["utils-support-datalake-subscribe"]
  CUR --> DOWN29["utils-support-datalake-webhook"]
  CUR --> DOWN30["utils-support-datasearch"]
  CUR --> DOWN31["utils-support-datasource"]
  CUR --> DOWN32["utils-support-datasync-agent"]
  CUR --> DOWN33["utils-support-date"]
  CUR --> DOWN34["utils-support-dbf"]
  CUR --> DOWN35["utils-support-debezium"]
  CUR --> DOWN36["utils-support-deeplearning-3d"]
  CUR --> DOWN37["utils-support-deeplearning-agentscope"]
  CUR --> DOWN38["utils-support-deeplearning-dl4j"]
  CUR --> DOWN39["utils-support-deeplearning-jitllm"]
  CUR --> DOWN40["utils-support-deeplearning-langchain4j"]
  CUR --> DOWN41["utils-support-deeplearning-laya"]
  CUR --> DOWN42["utils-support-deeplearning-mxnet"]
  CUR --> DOWN43["utils-support-deeplearning-ollama"]
  CUR --> DOWN44["utils-support-deeplearning-onnx"]
  CUR --> DOWN45["utils-support-deeplearning-opencv"]
  CUR --> DOWN46["utils-support-deeplearning-paddle"]
  CUR --> DOWN47["utils-support-deeplearning-pytorch"]
  CUR --> DOWN48["utils-support-deeplearning-safetensors"]
  CUR --> DOWN49["utils-support-deeplearning-sherpa"]
  CUR --> DOWN50["utils-support-deeplearning"]
  CUR --> DOWN51["utils-support-deeplearning-tensorflow"]
  CUR --> DOWN52["utils-support-deeplearning-weka"]
  CUR --> DOWN53["utils-support-deeplearning-wevisone"]
  CUR --> DOWN54["utils-support-desktop"]
  CUR --> DOWN55["utils-support-dht"]
  CUR --> DOWN56["utils-support-dingding"]
  CUR --> DOWN57["utils-support-dns"]
  CUR --> DOWN58["utils-support-docker"]
  CUR --> DOWN59["utils-support-duckdb"]
  CUR --> DOWN60["utils-support-elasticsearch"]
  CUR --> DOWN61["utils-support-email"]
  CUR --> DOWN62["utils-support-enhance"]
  CUR --> DOWN63["utils-support-excel"]
  CUR --> DOWN64["utils-support-fastjson"]
  CUR --> DOWN65["utils-support-feishu"]
  CUR --> DOWN66["utils-support-javacv-ffmpeg"]
  CUR --> DOWN67["utils-support-ffmpeg-rust"]
  CUR --> DOWN68["utils-support-ffmpeg"]
  CUR --> DOWN69["utils-support-filesearch"]
  CUR --> DOWN70["utils-support-filestorage"]
  CUR --> DOWN71["utils-support-filesystem"]
  CUR --> DOWN72["utils-support-flow"]
  CUR --> DOWN73["utils-support-flyway"]
  CUR --> DOWN74["utils-support-fory"]
  CUR --> DOWN75["utils-support-ftp"]
  CUR --> DOWN76["utils-support-geoip2"]
  CUR --> DOWN77["utils-support-git"]
  CUR --> DOWN78["utils-support-google"]
  CUR --> DOWN79["utils-support-greptimedb"]
  CUR --> DOWN80["utils-support-groovy"]
  CUR --> DOWN81["utils-support-gson"]
  CUR --> DOWN82["utils-support-guacamole"]
  CUR --> DOWN83["utils-support-h2"]
  CUR --> DOWN84["utils-support-hbase"]
  CUR --> DOWN85["utils-support-hibernate"]
  CUR --> DOWN86["utils-support-hprof"]
  CUR --> DOWN87["utils-support-html"]
  CUR --> DOWN88["utils-support-http"]
  CUR --> DOWN89["utils-support-httpclient"]
  CUR --> DOWN90["utils-support-huawei"]
  CUR --> DOWN91["utils-support-ibd"]
  CUR --> DOWN92["utils-support-ilink"]
  CUR --> DOWN93["utils-support-image-apng"]
  CUR --> DOWN94["utils-support-image"]
  CUR --> DOWN95["utils-support-influxdb"]
  CUR --> DOWN96["utils-support-ip2region"]
  CUR --> DOWN97["utils-support-jdk15on"]
  CUR --> DOWN98["utils-support-jetty"]
  CUR --> DOWN99["utils-support-json"]
  CUR --> DOWN100["utils-support-jvector"]
  CUR --> DOWN101["utils-support-jvppeteer"]
  CUR --> DOWN102["utils-support-kcp"]
  CUR --> DOWN103["utils-support-libreoffice"]
  CUR --> DOWN104["utils-support-log"]
  CUR --> DOWN105["utils-support-lucene"]
  CUR --> DOWN106["utils-support-maven"]
  CUR --> DOWN107["utils-support-meilisearch"]
  CUR --> DOWN108["utils-support-metrics"]
  CUR --> DOWN109["utils-support-milvus"]
  CUR --> DOWN110["utils-support-minio"]
  CUR --> DOWN111["utils-support-mock"]
  CUR --> DOWN112["utils-support-mqtt"]
  CUR --> DOWN113["utils-support-multipart"]
  CUR --> DOWN114["utils-support-mysql"]
  CUR --> DOWN115["utils-support-nats"]
  CUR --> DOWN116["utils-support-neo4j"]
  CUR --> DOWN117["utils-support-network"]
  CUR --> DOWN118["utils-support-ngrok"]
  CUR --> DOWN119["utils-support-nitrite"]
  CUR --> DOWN120["utils-support-ofd"]
  CUR --> DOWN121["utils-support-okhttp"]
  CUR --> DOWN122["utils-support-onlyoffice"]
  CUR --> DOWN123["utils-support-openai"]
  CUR --> DOWN124["utils-support-opensearch"]
  CUR --> DOWN125["utils-support-opentelemetry"]
  CUR --> DOWN126["utils-support-oracle"]
  CUR --> DOWN127["utils-support-osgi"]
  CUR --> DOWN128["utils-support-oshi"]
  CUR --> DOWN129["utils-support-otp"]
  CUR --> DOWN130["utils-support-pandoc"]
  CUR --> DOWN131["utils-support-parquet"]
  CUR --> DOWN132["utils-support-pay"]
  CUR --> DOWN133["utils-support-pay-wallet"]
  CUR --> DOWN134["utils-support-pdf"]
  CUR --> DOWN135["utils-support-playwright"]
  CUR --> DOWN136["utils-support-protobuf"]
  CUR --> DOWN137["utils-support-qdrant"]
  CUR --> DOWN138["utils-support-qiniu"]
  CUR --> DOWN139["utils-support-qq"]
  CUR --> DOWN140["utils-support-qqwry"]
  CUR --> DOWN141["utils-support-quarkus"]
  CUR --> DOWN142["utils-support-quartz"]
  CUR --> DOWN143["utils-support-questdb"]
  CUR --> DOWN144["utils-support-rabbitmq"]
  CUR --> DOWN145["utils-support-redis"]
  CUR --> DOWN146["utils-support-resilience4j"]
  CUR --> DOWN147["utils-support-retrofit"]
  CUR --> DOWN148["utils-support-retry"]
  CUR --> DOWN149["utils-support-rocksdb"]
  CUR --> DOWN150["utils-support-rpc-dubbo"]
  CUR --> DOWN151["utils-support-rpc-json"]
  CUR --> DOWN152["utils-support-rpc-sofa"]
  CUR --> DOWN153["utils-support-rpc-zmq"]
  CUR --> DOWN154["utils-support-rsocket"]
  CUR --> DOWN155["utils-support-runtime-apm"]
  CUR --> DOWN156["utils-support-runtime-core"]
  CUR --> DOWN157["utils-support-runtime-plugin"]
  CUR --> DOWN158["utils-support-runtime-protocol"]
  CUR --> DOWN159["utils-support-runtime-shell"]
  CUR --> DOWN160["utils-support-runtime-spy"]
  CUR --> DOWN161["utils-support-s3"]
  CUR --> DOWN162["utils-support-sentinel"]
  CUR --> DOWN163["utils-support-serialize"]
  CUR --> DOWN164["utils-support-shardingv5"]
  CUR --> DOWN165["utils-support-shield"]
  CUR --> DOWN166["utils-support-skywalking"]
  CUR --> DOWN167["utils-support-smb"]
  CUR --> DOWN168["utils-support-sms"]
  CUR --> DOWN169["utils-support-socketio"]
  CUR --> DOWN170["utils-support-solr"]
  CUR --> DOWN171["utils-support-sonnetdb"]
  CUR --> DOWN172["utils-support-spring"]
  CUR --> DOWN173["utils-support-sqlite"]
  CUR --> DOWN174["utils-support-ssh"]
  CUR --> DOWN175["utils-support-support"]
  CUR --> DOWN176["utils-support-symmetric"]
  CUR --> DOWN177["utils-support-syslog"]
  CUR --> DOWN178["utils-support-tablesaw"]
  CUR --> DOWN179["utils-support-tailscale"]
  CUR --> DOWN180["utils-support-tdengine"]
  CUR --> DOWN181["utils-support-tika"]
  CUR --> DOWN182["utils-support-tinypinyin"]
  CUR --> DOWN183["utils-support-tomcat"]
  CUR --> DOWN184["utils-support-trace"]
  CUR --> DOWN185["utils-support-travel"]
  CUR --> DOWN186["utils-support-tshark"]
  CUR --> DOWN187["utils-support-ueba"]
  CUR --> DOWN188["utils-support-undertow"]
  CUR --> DOWN189["utils-support-vector"]
  CUR --> DOWN190["utils-support-weaviate"]
  CUR --> DOWN191["utils-support-webdav"]
  CUR --> DOWN192["utils-support-webrtc"]
  CUR --> DOWN193["utils-support-webview"]
  CUR --> DOWN194["utils-support-wechat"]
  CUR --> DOWN195["utils-support-winrm"]
  CUR --> DOWN196["utils-support-word"]
  CUR --> DOWN197["utils-support-xunfei"]
  CUR --> DOWN198["utils-support-zstd"]
  CUR --> DOWN199["utils-support-zvec"]
  CUR --> DOWN200["utils-support-zxing"]
```

## 上游（本模块直接依赖）

| 坐标 | scope | optional |
| --- | --- | --- |
| `org.slf4j:slf4j-api` | compile |  |
| `com.google.guava:guava` | compile |  |
| `org.eclipse.collections:eclipse-collections` | compile |  |
| `com.fasterxml.jackson.core:jackson-databind` | compile |  |
| `com.fasterxml.jackson.datatype:jackson-datatype-jsr310` | compile |  |
| `io.projectreactor:reactor-core` | compile |  |
| `org.junit.jupiter:junit-jupiter` | test |  |
| `net.lingala.zip4j:zip4j` | test |  |
| `org.apache.commons:commons-compress` | test |  |
| `com.h2database:h2` | test |  |
| `org.xerial:sqlite-jdbc` | test |  |

## 下游（同仓反向依赖本模块）

- `utils-support-acme-starter`
- `utils-support-affinity-starter`
- `utils-support-alibaba-starter`
- `utils-support-apollo-starter`
- `utils-support-armeria-starter`
- `utils-support-asm-starter`
- `utils-support-aspose-starter`
- `utils-support-ast-starter`
- `utils-support-asynctask-starter`
- `utils-support-baidu-starter`
- `utils-support-calcite-starter`
- `utils-support-captcha-starter`
- `utils-support-cdp-starter`
- `utils-support-chronicle-starter`
- `utils-support-claude-starter`
- `utils-support-cloudflare-starter`
- `utils-support-cloudflared-starter`
- `utils-support-crawler-starter`
- `utils-support-crypto-starter`
- `utils-support-datalake-query-starter`
- `utils-support-datalake-sink-bacnet-starter`
- `utils-support-datalake-sink-dnp3-starter`
- `utils-support-datalake-sink-modbus-starter`
- `utils-support-datalake-sink-opcua-starter`
- `utils-support-datalake-sink-rfid-starter`
- `utils-support-datalake-sink-s7-starter`
- `utils-support-datalake-sink-starter`
- `utils-support-datalake-starter`
- `utils-support-datalake-subscribe-starter`
- `utils-support-datalake-webhook-starter`
- `utils-support-datasearch-starter`
- `utils-support-datasource-starter`
- `utils-support-datasync-agent-starter`
- `utils-support-date-starter`
- `utils-support-dbf-starter`
- `utils-support-debezium-starter`
- `utils-support-deeplearning-3d-starter`
- `utils-support-deeplearning-agentscope-starter`
- `utils-support-deeplearning-dl4j-starter`
- `utils-support-deeplearning-jitllm-starter`
- `utils-support-deeplearning-langchain4j-starter`
- `utils-support-deeplearning-laya-starter`
- `utils-support-deeplearning-mxnet-starter`
- `utils-support-deeplearning-ollama-starter`
- `utils-support-deeplearning-onnx-starter`
- `utils-support-deeplearning-opencv-starter`
- `utils-support-deeplearning-paddle-starter`
- `utils-support-deeplearning-pytorch-starter`
- `utils-support-deeplearning-safetensors-starter`
- `utils-support-deeplearning-sherpa-starter`
- `utils-support-deeplearning-starter`
- `utils-support-deeplearning-tensorflow-starter`
- `utils-support-deeplearning-weka-starter`
- `utils-support-deeplearning-wevisone-starter`
- `utils-support-desktop-starter`
- `utils-support-dht-starter`
- `utils-support-dingding-starter`
- `utils-support-dns-starter`
- `utils-support-docker-starter`
- `utils-support-duckdb-starter`
- `utils-support-elasticsearch-starter`
- `utils-support-email-starter`
- `utils-support-enhance-starter`
- `utils-support-excel-starter`
- `utils-support-fastjson-starter`
- `utils-support-feishu-starter`
- `utils-support-javacv-ffmpeg-starter`
- `utils-support-ffmpeg-rust-starter`
- `utils-support-ffmpeg-starter`
- `utils-support-filesearch-starter`
- `utils-support-filestorage-starter`
- `utils-support-filesystem-starter`
- `utils-support-flow-starter`
- `utils-support-flyway-starter`
- `utils-support-fory-starter`
- `utils-support-ftp-starter`
- `utils-support-geoip2-starter`
- `utils-support-git-starter`
- `utils-support-google-starter`
- `utils-support-greptimedb-starter`
- `utils-support-groovy-starter`
- `utils-support-gson-starter`
- `utils-support-guacamole-starter`
- `utils-support-h2-starter`
- `utils-support-hbase-starter`
- `utils-support-hibernate-starter`
- `utils-support-hprof-starter`
- `utils-support-html-starter`
- `utils-support-http-starter`
- `utils-support-httpclient-starter`
- `utils-support-huawei-starter`
- `utils-support-ibd-starter`
- `utils-support-ilink-starter`
- `utils-support-image-apng-starter`
- `utils-support-image-starter`
- `utils-support-influxdb-starter`
- `utils-support-ip2region-starter`
- `utils-support-jdk15on-starter`
- `utils-support-jetty-starter`
- `utils-support-json-starter`
- `utils-support-jvector-starter`
- `utils-support-jvppeteer-starter`
- `utils-support-kcp-starter`
- `utils-support-libreoffice-starter`
- `utils-support-log-starter`
- `utils-support-lucene-starter`
- `utils-support-maven-starter`
- `utils-support-meilisearch-starter`
- `utils-support-metrics-starter`
- `utils-support-milvus-starter`
- `utils-support-minio-starter`
- `utils-support-mock-starter`
- `utils-support-mqtt-starter`
- `utils-support-multipart-starter`
- `utils-support-mysql-starter`
- `utils-support-nats-starter`
- `utils-support-neo4j-starter`
- `utils-support-network-starter`
- `utils-support-ngrok-starter`
- `utils-support-nitrite-starter`
- `utils-support-ofd-starter`
- `utils-support-okhttp-starter`
- `utils-support-onlyoffice-starter`
- `utils-support-openai-starter`
- `utils-support-opensearch-starter`
- `utils-support-opentelemetry-starter`
- `utils-support-oracle-starter`
- `utils-support-osgi-starter`
- `utils-support-oshi-starter`
- `utils-support-otp-starter`
- `utils-support-pandoc-starter`
- `utils-support-parquet-starter`
- `utils-support-pay-starter`
- `utils-support-pay-wallet-starter`
- `utils-support-pdf-starter`
- `utils-support-playwright-starter`
- `utils-support-protobuf-starter`
- `utils-support-qdrant-starter`
- `utils-support-qiniu-starter`
- `utils-support-qq-starter`
- `utils-support-qqwry-starter`
- `utils-support-quarkus-starter`
- `utils-support-quartz-starter`
- `utils-support-questdb-starter`
- `utils-support-rabbitmq-starter`
- `utils-support-redis-starter`
- `utils-support-resilience4j-starter`
- `utils-support-retrofit-starter`
- `utils-support-retry-starter`
- `utils-support-rocksdb-starter`
- `utils-support-rpc-dubbo-starter`
- `utils-support-rpc-json-starter`
- `utils-support-rpc-sofa-starter`
- `utils-support-rpc-zmq-starter`
- `utils-support-rsocket-starter`
- `utils-support-runtime-apm`
- `utils-support-runtime-core`
- `utils-support-runtime-plugin`
- `utils-support-runtime-protocol`
- `utils-support-runtime-shell`
- `utils-support-runtime-spy`
- `utils-support-s3-starter`
- `utils-support-sentinel-starter`
- `utils-support-serialize-starter`
- `utils-support-shardingv5-starter`
- `utils-support-shield-starter`
- `utils-support-skywalking-starter`
- `utils-support-smb-starter`
- `utils-support-sms-starter`
- `utils-support-socketio-starter`
- `utils-support-solr-starter`
- `utils-support-sonnetdb-starter`
- `utils-support-spring-starter`
- `utils-support-sqlite-starter`
- `utils-support-ssh-starter`
- `utils-support-support-starter`
- `utils-support-symmetric-starter`
- `utils-support-syslog-starter`
- `utils-support-tablesaw-starter`
- `utils-support-tailscale-starter`
- `utils-support-tdengine-starter`
- `utils-support-tika-starter`
- `utils-support-tinypinyin-starter`
- `utils-support-tomcat-starter`
- `utils-support-trace-starter`
- `utils-support-travel-starter`
- `utils-support-tshark-starter`
- `utils-support-ueba-starter`
- `utils-support-undertow-starter`
- `utils-support-vector-starter`
- `utils-support-weaviate-starter`
- `utils-support-webdav-starter`
- `utils-support-webrtc-starter`
- `utils-support-webview-starter`
- `utils-support-wechat-starter`
- `utils-support-winrm-starter`
- `utils-support-word-starter`
- `utils-support-xunfei-starter`
- `utils-support-zstd-starter`
- `utils-support-zvec-starter`
- `utils-support-zxing-starter`

## 归类

- 同仓内部：无
- 外部基础 starter：无
- 第三方：`org.slf4j:slf4j-api`、`com.google.guava:guava`、`org.eclipse.collections:eclipse-collections`、`com.fasterxml.jackson.core:jackson-databind`、`com.fasterxml.jackson.datatype:jackson-datatype-jsr310`、`io.projectreactor:reactor-core`、`org.junit.jupiter:junit-jupiter`、`net.lingala.zip4j:zip4j`、`org.apache.commons:commons-compress`、`com.h2database:h2`、`org.xerial:sqlite-jdbc`

> 依赖方向铁律：只能向下依赖（`spring-api-support-*` → `spring-support-*` → `utils-support-*`）；跨仓不得反向。改动依赖后请重跑生成器。
