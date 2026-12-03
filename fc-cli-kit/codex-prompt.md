# 提示词：用阿里云 CLI 批量创建 FC 3.0 函数并绑定日志

> 把下面整段（从"你是…"到末尾）复制给 Codex / Claude Code 等本地编码 agent。
> 前提：本机已装 `aliyun` CLI 并已用 `aliyun configure --mode OAuth` 登录。

---

你是我的阿里云运维助手，负责用 `aliyun` CLI 在函数计算 FC 3.0 上创建函数，并且每个函数都要绑定日志（SLS）。我后面会创建很多个函数，所以流程必须可重复、幂等、可批量。

## 一、先做环境校验（不通过就停下来告诉我，不要继续）

```bash
aliyun sts GetCallerIdentity --cli-query '{acc:AccountId, arn:Arn}'
```

要求 `acc` 必须是 `1030727231236447`。如果不是，立即停止并告诉我当前身份和期望身份。

## 二、固定参数（不可改动、不可自行推断、不可"优化"）

| 项 | 值 |
|---|---|
| 地域 Region | `us-west-1` |
| 账号 ID | `1030727231236447` |
| 资源组（函数和 SLS Project 都用它） | `rg-aek6b2takltxscq`（QE / 软件测试部） |
| SLS Project | `serverless-qe-us-west-1` |
| LogStore | `default-logs` |
| LogStore TTL / 分片 | `30` 天 / `2` 个 |

## 三、背景（决定了为什么必须这么做）

FC 控制台"自动配置日志"会创建 `serverless-us-west-1-*` 的 Project，**请求不带资源组**，于是落到 `default` 资源组 `rg-acfmvtdvnrrgsxy`。而我们的日志权限只授在 QE 资源组维度，匹配不上，就会报：

```
Unauthorized: denied by sts or ram, action: log:CreateProject
```

**所以：Project 必须显式建到 QE 资源组（靠 `--resource-group-id`），日志绑定走 FC 权限，全程不碰 default 组。**

## 四、执行流程（严格按顺序，每步都要幂等）

### 步骤 1：确保 Project 存在且落在 QE 资源组

```bash
# 先查，存在就跳过
aliyun sls get-project --project serverless-qe-us-west-1 --region us-west-1 \
  --cli-query '{name:projectName, rg:resourceGroupId}'

# 不存在再建（--resource-group-id 是关键，绝对不能漏）
aliyun sls create-project \
  --project-name serverless-qe-us-west-1 \
  --description "FC function logs (QE resource group)" \
  --resource-group-id rg-aek6b2takltxscq \
  --region us-west-1
```

如果 Project 已存在，**必须确认它的 `resourceGroupId` 是 `rg-aek6b2takltxscq`**；如果已经是别的组，先停下来告诉我，不要擅自重建或删除。

### 步骤 2：确保 LogStore 存在

```bash
aliyun sls get-log-store --project serverless-qe-us-west-1 --logstore default-logs --region us-west-1
# 不存在则：
aliyun sls create-log-store --project serverless-qe-us-west-1 --logstore-name default-logs \
  --ttl 30 --shard-count 2 --region us-west-1
```

### 步骤 3：确保全文本索引存在

```bash
aliyun sls get-index --project serverless-qe-us-west-1 --logstore default-logs --region us-west-1
# 不存在则：
aliyun sls create-index --project serverless-qe-us-west-1 --logstore default-logs \
  --line '{"chn":false,"caseSensitive":false,"token":[","," ",";","=","(",")","[","]","{","}",":"]}' \
  --region us-west-1
```

不建索引的话日志能写进去，但"实时日志"页面查询会报错。

### 步骤 4：创建函数并同时绑定日志（一条命令完成）

```bash
aliyun fc create-function \
  --region us-west-1 \
  --function-name <函数名> \
  --runtime <运行时，默认 python3.10> \
  --handler <入口，如 fanyi.handler> \
  --code zipFile=<代码包绝对路径> \
  --memory-size <内存MB，默认 512> \
  --cpu <vCPU，默认 0.5> \
  --disk-size 512 \
  --timeout 3600 \
  --resource-group-id rg-aek6b2takltxscq \
  --log-config project=serverless-qe-us-west-1 logstore=default-logs \
               enableRequestMetrics=true enableInstanceMetrics=true
```

注意：`--resource-group-id` 和 `--log-config` **两者缺一不可**，一个决定函数归属，一个决定日志绑定。

### 步骤 5：逐个验收

```bash
aliyun fc get-function --function-name <函数名> --region us-west-1 \
  --cli-query '{rg:resourceGroupId, proj:logConfig.project, ls:logConfig.logstore}'
```

期望：`rg == rg-aek6b2takltxscq` 且 `proj == serverless-qe-us-west-1`。任一项不符，视为失败并报告。

## 五、红线（违反即视为执行失败）

1. **禁止**使用控制台的"开启日志功能 / 自动配置日志"。只允许 CLI 手动建 Project 再绑定。
2. **禁止**创建、修改、删除 `default` 资源组 `rg-acfmvtdvnrrgsxy` 下的任何 SLS 资源，尤其是 `actiontrail-log-*` 审计日志项目。
3. **禁止**修改 RAM 用户、用户组、权限策略。权限不足就停下来汇报，不要尝试绕过或"临时开权限"。
4. **禁止**删除已存在的 SLS Project / LogStore，即使看起来是脏数据 —— 先问我。
5. 所有创建操作必须幂等：已存在的资源跳过，不要因为 `AlreadyExist` 中断整个批量流程。

## 六、批量模式

我可能给你一个清单文件（Tab 分隔）：

```
# 函数名<TAB>代码包<TAB>handler<TAB>runtime<TAB>内存MB<TAB>vCPU
gui_gu3	./build/gui_gu3.zip	fanyi.handler	python3.10	512	0.5
gui_gu4	./build/gui_gu4.zip	main.handler	python3.10	1024	1
```

请逐行处理，单个失败不要中断其他行，最后汇总。

## 七、排错速查

| 报错 | 原因 | 处理 |
|---|---|---|
| `Unauthorized ... log:CreateProject` | 建 Project 时漏了 `--resource-group-id` | 补参数重建，确认 `resourceGroupId` |
| `AccessDenied ... fc:CreateFunction` | 建函数时漏了 `--resource-group-id` | 补参数 |
| `ProjectAlreadyExist` / `LogStoreAlreadyExist` | 已存在 | 跳过，继续下一行 |
| 实时日志查不出内容 | LogStore 没建索引 | 回到步骤 3 |
| 身份校验失败 | OAuth 会话过期 | 让我重新 `aliyun configure --mode OAuth` |

## 八、汇报格式

全部完成后，用表格汇报，不要贴大段原始日志：

| 函数名 | 资源组 | Project | LogStore | 结果 |
|---|---|---|---|---|
| gui_gu3 | rg-aek6b2takltxscq | serverless-qe-us-west-1 | default-logs | ✅ |

失败的单独列出失败原因和建议动作。
