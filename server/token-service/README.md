# OneLine Standalone 临时凭证服务

单设备版本对外只提供 `POST /oneline/v1/secret`。手机用独立的设备授权码通过 HTTPS 请求，正文为 `{}`。服务端只向 [OpenAI Realtime client secrets](https://developers.openai.com/api/reference/resources/realtime/subresources/client_secrets/methods/create/) 请求临时凭证。录音与练习结果不经过此服务。

## 运行

使用 Python 3.11+ 和 uv。在本目录执行以下命令测试，无需真实密钥。

```sh
uv sync --locked
uv run --locked python -m unittest -v
```

部署时由进程管理器注入两个环境变量。将秘密放在代码库外、仅服务用户可读的文件或密钥管理器中。不要提交真实值，禁止在代理或调试日志中记录授权头、请求体及响应体。

| 变量 | 用途 |
| --- | --- |
| `OPENAI_API_KEY` | 专用 OpenAI 项目密钥，留在服务端 |
| `ONELINE_DEVICE_TOKEN` | 单设备独立随机令牌，建议 32 字节随机数的十六进制编码，最少 24 个可见 ASCII 字符，不能使用 OpenAI 密钥 |

在已有 HTTPS 反向代理后运行，示例命令如下。

```sh
uv run --locked uvicorn app:app --host 127.0.0.1 --port 8790 --workers 1 --no-access-log
```

代理只转发完整路径 `/oneline/v1/secret`，保留 Authorization 头及路径前缀，禁用缓存，建议限制请求体为 1 KiB，限制失败鉴权请求频率。手机只填 HTTPS 站点根地址或带 `/oneline` 的地址。

成功响应中 `data.secret_key` 为临时凭证，`data.expires_at` 为 Unix 秒，`data.model` 为 `gpt-realtime-2.1`。授权失败返回 401，限流返回 429，上游失败返回 502，超时返回 504。配置缺失时服务拒绝启动。

临时凭证有效期设为 600 秒。单进程内存限流为每分钟 10 次已通过鉴权的申请，重启会清零。凭证在过期前可能创建多个会话，限流无法充当费用上限。设备丢失后更换设备令牌并重启，新申请将使用新令牌，已发放的凭证和已建立的会话仍可能继续有效。
