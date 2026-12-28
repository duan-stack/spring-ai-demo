# Spring AI + DeepSeek 对话 Demo

一个单轮问答示例，回复支持流式输出：浏览器 → Spring MVC → Spring AI `ChatClient` → 兼容 Chat Completions 的模型服务。无需数据库或 Node.js。服务只监听 `127.0.0.1`，不包含用户鉴权，请勿直接暴露到公网。

## 启动（Windows PowerShell）

默认使用 DeepSeek 官方接口。`spring.ai.openai` 是兼容客户端的配置前缀，不代表请求发往 OpenAI。使用默认配置时只需要设置 `AI_API_KEY`，不要把密钥写进配置文件。若之前设置过 `AI_BASE_URL` 或 `AI_MODEL`，请先清除旧值。

准备 JDK 17 或 21。项目自带 Maven Wrapper，第一次构建需要联网下载依赖。

```powershell
cd E:\workspace\my\spring-ai-demo
$env:AI_API_KEY = [System.Net.NetworkCredential]::new('', (Read-Host 'DeepSeek API Key' -AsSecureString)).Password
.\mvnw.cmd spring-boot:run
```

在浏览器打开 <http://127.0.0.1:8091/>。按 `Ctrl+C` 结束运行。也可在 IntelliJ IDEA 中打开 `pom.xml`，给启动类 `SpringAiDemoApplication` 的运行配置设置环境变量后运行。

未设置密钥也能启动并浏览首页，但不会向模型发送问题。密钥只放在服务端环境变量中，不写入源码。示例命令只修改当前 PowerShell 会话，使用后可执行 `Remove-Item Env:AI_API_KEY` 清除。

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `AI_API_KEY` | 未配置 | 新生成的 DeepSeek API Key |
| `AI_BASE_URL` | `https://api.deepseek.com` | 基础地址，包含服务要求的版本前缀，不含 `/chat/completions` |
| `AI_MODEL` | `deepseek-flash` | 改为所选服务实际提供的模型 ID |
| `SERVER_PORT` | `8091` | 应用端口 |

切换兼容服务时，请同时确认地址、模型名和对应密钥，只向可信服务发送请求。变量修改后重启应用。若使用免鉴权的本地兼容服务，可将 `AI_API_KEY` 设为非敏感占位值 `local`，并设置实际的本地地址和模型名。

## 接口

`GET /api/model` 返回模型名称和是否已填写密钥，不验证凭据是否有效。`POST /api/chat` 接收 JSON，每次独立提问，不保存聊天记录。

```powershell
$body = @{message = '用一个例子解释 Spring AI 的 ChatClient'} | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8091/api/chat' `
  -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

成功时读取 `answer`；失败时读取 `error`。返回 400 表示问题为空或超过 4000 字符，503 表示未配置密钥，502 表示模型请求失败或没有返回文本。

`POST /api/chat/stream` 接收同样的 JSON，返回 `text/event-stream`（Server-Sent Events），首页使用的就是这个接口。事件类型：

| 事件 | data | 含义 |
| --- | --- | --- |
| `delta` | `{"text":"..."}` | 一段新增的回复文本，按顺序拼接即完整回复 |
| `done` | `{}` | 正常生成结束 |
| `error` | `{"error":"..."}` | 生成中途失败，前面已收到的文本仍有效 |

开流之前的校验失败（400 / 503）仍以 JSON 返回，和 `/api/chat` 一致；流开始后上游再出错，HTTP 状态已是 200，只能通过 `error` 事件通知。用 curl 观察流式返回：

```powershell
curl.exe -N -X POST 'http://127.0.0.1:8091/api/chat/stream' -H 'Content-Type: application/json' -d '{"message":"hello"}'
```

## 阅读顺序

1. `pom.xml`：Spring Boot 4.2.1、Spring AI 2.1.1 BOM 与模型 Starter。
2. `src/main/resources/application.yml`：连接和模型配置。
3. `src/main/java/com/example/springaidemo/ChatController.java`：通过 `ChatClient.Builder` 设置系统提示词，用 `UserMessage` 传入原始文本；`/api/chat` 用 `.call().content()` 获取整段回复，`/api/chat/stream` 用 `.stream().content()` 得到 `Flux<String>` 文本增量并包装为 SSE 事件。
4. `src/main/resources/static/index.html`：原生 HTML 和 JavaScript，用 `fetch` 读取响应流并解析 SSE，边收边写入页面。
5. `src/test/java/com/example/springaidemo/ChatIntegrationTest.java`：本地 HTTP 服务模拟模型（包括 `data: ...` 分块 + `[DONE]` 的流式响应），验证请求与错误处理，不调用真实模型。

## 测试和打包

```powershell
.\mvnw.cmd test
.\mvnw.cmd clean package
java -jar target\spring-ai-demo-0.0.1-SNAPSHOT.jar
```
