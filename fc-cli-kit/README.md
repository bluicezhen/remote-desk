# FC 3.0 创建函数 + 日志绑定 工具包

> 给 `ex_dafu.wang` 用。本目录三个文件：
> - `README.md`（本文）— 装 CLI、登录、怎么用
> - `create-fc-with-log.sh` — 幂等脚本，一条命令建函数并绑日志
> - `codex-prompt.md` — 直接粘给 Codex / Claude Code 的提示词

---

## 为什么不能直接点控制台

控制台建函数时开启"日志功能"，会自动去建一个 `serverless-us-west-1-*` 的 SLS Project，**且请求里不带资源组**，于是这个 Project 落到 **default 资源组**（`rg-acfmvtdvnrrgsxy`）。

而 QE 组的 `AliyunLogFullAccess` 只授在 **QE 资源组**（`rg-aek6b2takltxscq`）这个维度，匹配不上，就会报：

```
没有权限创建日志服务 Project
Error: Unauthorized: denied by sts or ram, action: log:CreateProject,
       resource: acs:log:us-west-1:1030727231236447:project/serverless-us-west-1-...
```

**结论：不是没授权，是授权的作用域（QE 组）和日志项目的落点（default 组）不是同一个资源组。**

绕开的办法：**先把 SLS Project 建到 QE 资源组里**（`CreateProject` 支持 `resourceGroupId` 参数），再把函数指向它。绑定这一步走 FC 权限，不碰 `log:CreateProject`，所以全程不需要 default 组的任何授权。

---

## 0. 装 CLI 并登录

**安装**

```bash
# macOS
brew install aliyun-cli

# Linux / macOS 通用
curl -sL https://aliyuncli.alicdn.com/install.sh | bash

# Windows：下载 https://github.com/aliyun/aliyun-cli/releases 的 windows-amd64.zip，解压后把 aliyun.exe 放进 PATH
```

**登录**（用你自己的 RAM 账号，浏览器授权，不用配 AccessKey）

```bash
aliyun configure --mode OAuth
```

**验证**（必须看到 `1030727231236447`）

```bash
aliyun sts GetCallerIdentity
```

---

## 1. 创建函数（一条命令）

```bash
chmod +x create-fc-with-log.sh

# 最简：默认 python3.10 / 512MB / 0.5 vCPU
./create-fc-with-log.sh gui_gu3 ./gui_gu3.zip fanyi.handler

# 指定运行时和规格
./create-fc-with-log.sh gui_gu3 ./gui_gu3.zip fanyi.handler python3.10 512 0.5
```

脚本会自动按顺序完成（**全部幂等，重复跑不会报错**）：

| 步骤 | 动作 | 鉴权用的权限 | 落在哪个资源组 |
|---|---|---|---|
| 0 | 校验账号 | `sts:GetCallerIdentity` | — |
| 1 | 建 SLS Project `serverless-qe-us-west-1` | `log:CreateProject` | **QE**（显式指定） |
| 2 | 建 LogStore `default-logs` | `log:CreateLogStore` | QE（随 Project） |
| 3 | 建全文本索引 | `log:CreateIndex` | QE（随 Project） |
| 4 | 建函数 + 绑日志 | `fc:CreateFunction` | **QE**（显式指定） |
| 5 | 验收资源组与 logConfig | `fc:GetFunction` | — |

一条命令建函数时，请求体实际是（`--cli-dry-run` 可自行验证）：

```json
{
  "functionName": "gui_gu3",
  "resourceGroupId": "rg-aek6b2takltxscq",
  "logConfig": {
    "project": "serverless-qe-us-west-1",
    "logstore": "default-logs",
    "enableRequestMetrics": true,
    "enableInstanceMetrics": true
  }
}
```

---

## 2. 批量创建（要建很多个）

准备一个 **Tab 分隔**的清单 `functions.tsv`：

```
# 函数名	代码包	handler	[运行时]	[内存MB]	[vCPU]
gui_gu3	./build/gui_gu3.zip	fanyi.handler	python3.10	512	0.5
gui_gu4	./build/gui_gu4.zip	main.handler	python3.10	1024	1
gui_gu5	./build/gui_gu5.zip	app.handler	python3.12	512	0.5
```

```bash
./create-fc-with-log.sh --manifest functions.tsv
```

所有函数共用同一个 Project `serverless-qe-us-west-1` + LogStore `default-logs`，日志里带函数名可区分。想按函数隔离日志，用环境变量覆盖：

```bash
SLS_PROJECT=serverless-qe-us-west-1 LOGSTORE=fc-gui_gu3 ./create-fc-with-log.sh gui_gu3 ./gui_gu3.zip fanyi.handler
```

---

## 3. 验收

```bash
# 看函数：资源组对不对、日志绑没绑上
aliyun fc get-function --function-name gui_gu3 --region us-west-1 \
  --cli-query '{rg:resourceGroupId, proj:logConfig.project, ls:logConfig.logstore}'
```

期望输出：

```json
{ "rg": "rg-aek6b2takltxscq", "proj": "serverless-qe-us-west-1", "ls": "default-logs" }
```

再确认 Project 落对了资源组：

```bash
aliyun sls get-project --project serverless-qe-us-west-1 --region us-west-1 \
  --cli-query '{projectName:projectName, rg:resourceGroupId}'
```

控制台 → 函数 → **实时日志** 能看到输出即全部打通。

---

## 4. 排错对照表

| 报错 | 真实原因 | 处理 |
|---|---|---|
| `Unauthorized ... action: log:CreateProject` | 建 Project 时**漏了** `--resource-group-id`（落到 default 组） | 补上参数重建；确认 Project 的 `resourceGroupId` 是 `rg-aek6b2takltxscq` |
| `AccessDenied ... fc:CreateFunction` | 建函数时漏了 `--resource-group-id`（函数落到 default 组） | 补上参数 |
| 日志能写但"实时日志"查不出来 | LogStore 没建索引 | `aliyun sls create-index` 或控制台开启索引 |
| `ProjectAlreadyExist` | 正常，脚本已做幂等 | 忽略 |
| CLI 提示未登录 / 账号不对 | OAuth 会话过期 | 重新 `aliyun configure --mode OAuth` |

---

## 5. 红线（不要做）

1. **不要**用控制台"开启日志功能 / 自动配置日志"——一定再次报错，它是问题源头。
2. **不要**创建、修改、删除 `default` 资源组（`rg-acfmvtdvnrrgsxy`）下的任何 SLS 资源，尤其 `actiontrail-log-*`（审计日志）。
3. **不要**自己改 RAM 策略/授权。权限不够就停下来反馈，别尝试绕过。
4. `--resource-group-id` 是本方案的关键，**两个创建命令都必须带**，缺一个就回到原点。
