# TeamPulse

课程小组项目进度风险预警与贡献分析系统。已完成 R01～R20（本地实现与自动化验证；部署与真实 MySQL 演示验收见交接文档未验证项）。登录后可用课程项目、任务看板、工作记录与成果审核、依赖与计划、风险看板、互评与贡献分析、申诉补证、报告生成、审计查询及归档恢复。

- [R16～R20 申诉、报告、审计归档与部署交接](docs/第16至20轮申诉报告审计归档部署交接.md) 包含 017～019 升级步骤、接口清单、测试结果、备份恢复与演示部署说明。

- [R11～R15 进度看板、互评、贡献与发布交接](docs/第11至15轮进度看板互评贡献交接.md) 包含 011～016 升级步骤与 R16 接手入口。

- [R06～R10 工作记录、审核、依赖、计划与风险交接](docs/第06至10轮工作记录审核依赖计划与风险交接.md) 包含 006～010 升级步骤、接口清单、验收结果与 R11 接手说明。

- [R05 状态与离组交接](docs/第05轮状态与离组交接.md) 包含升级步骤、权限、界面截图与 R06 接手说明。

- [R01～R03 审查记录](docs/R01至R03审查.md) 和 [R04 操作、升级与交接](docs/第04轮任务与分工交接.md)

- [第 02～03 轮交接](docs/第02至03轮课程与小组交接.md) 包含数据库升级、操作示例、权限边界和 R04 接手说明。

- [四阶段接力实施计划](docs/四阶段接力实施计划.md) 将 15 个用例安排为 20 轮，每人建议主责 5 轮。表中列出各轮工作量、依赖、交付物与验收条件。
- [第 01 轮账号权限交接](docs/第01轮账号权限交接.md) 包含接口、首个管理员初始化、验收步骤及 R02 开发入口。

## 先验证工程

IDEA 打开仓库根目录，以 JDK 21 导入 Maven 工程。使用 Node.js 24。以下命令在根目录的 PowerShell 中运行。

```powershell
.\mvnw.cmd verify
npm.cmd --prefix frontend ci
npm.cmd --prefix frontend run build
```

已安装 Maven 时也可执行 `mvn verify`。后端测试采用 test 配置、内存 H2 和随机本地端口。保持 test 数据源为内存库，避免在测试进程中设置外部数据源覆盖项。

## 本地运行

1. 在独立 MySQL 8.4 开发实例准备名为 `teampulse` 的空库和专用账号。初始化需要 `CREATE`、`REFERENCES`、`INDEX`、`ALTER` 及查询、新增、更新和删除（`SELECT, INSERT, UPDATE, DELETE`，R08 依赖移除与 R10 风险关联任务同步均需 `DELETE` 权限）权限。空库按下一步自动建表。已有开发库先备份；若开发账号此前未授予 `DELETE` 权限，请用管理员执行 `GRANT DELETE ON teampulse.* TO 'teampulse'@'127.0.0.1';`。早期版本按需补齐 002、003，再按 [R04 升级说明](docs/第04轮任务与分工交接.md) 执行 003b 和两份 004 脚本，达到 R04 后执行 [005_status_handover.sql](src/main/resources/db/005_status_handover.sql)，达到 R05 后依次执行 006～010 脚本，达到 R10 后执行 011～016（见 [R11～R15 交接](docs/第11至15轮进度看板互评贡献交接.md)），达到 R15 后执行 017～020（见 [R16～R20 交接](docs/第16至20轮申诉报告审计归档部署交接.md)）。若已有同名业务库，改用独立实例。
2. 在根目录的 PowerShell 中设置连接参数。下面示例通过提示录入开发库密码，首次运行启用自动建表。

```powershell
$env:DB_HOST = '127.0.0.1'
$env:DB_PORT = '3306'
$env:DB_USER = 'teampulse'
$env:DB_PASSWORD = [Net.NetworkCredential]::new('', (Read-Host '开发库密码' -AsSecureString)).Password
$env:DB_INIT_MODE = 'always'
.\mvnw.cmd spring-boot:run
```

首次成功启动后，在后续启动时省略 `DB_INIT_MODE`。若沿用此终端，停止后端后先执行 `Remove-Item Env:DB_INIT_MODE`。默认关闭自动建表。也可在 IDEA 为 TeamPulseApplication 配置相同环境变量，使用默认 dev 配置。API 位于 `http://127.0.0.1:8080/api`。已有开发库升级到 R15 后依次执行 `017_appeal.sql`、`018_report.sql`、`019_audit_archive.sql`、`020_appeal_reason_and_evidence_link.sql`，详见 [R16～R20 交接](docs/第16至20轮申诉报告审计归档部署交接.md)。

3. 另开终端，在根目录执行 `npm.cmd --prefix frontend run dev`，访问 `http://127.0.0.1:5173`。Vite 原路径转发 /api。首次访问选择“去注册”。新账号默认是学生，教师身份由管理员授予，详见交接文档。

## 配置与分层

`JWT_SECRET` 使用至少 32 字节随机数据的 Base64 编码。开发环境未提供时每次启动生成临时密钥，重启后需重新登录。演示环境必须独立提供密钥。`JWT_EXPIRE_MINUTES` 默认为 60。开发环境预留成果文件目录为用户目录下的 .teampulse/files，可通过 STORAGE_PATH 修改。个人配置、口令、令牌、证书私钥和成果文件均不提交。

Vue 页面在 frontend。后端 src/main/java/org/example/teampulse 下的 api、application、domain、repository、infrastructure 分别为接口、应用服务、领域、仓储接口和基础设施。应用服务分 auth、collaboration、monitoring、evaluation、reporting。接口统一返回 code、message、data、timestamp，分页使用 pageNum、pageSize，时间按 Asia/Shanghai 和 yyyy-MM-dd HH:mm:ss 展示。

## 课程演示环境

先完成两项构建。在根目录本地 .env 文件或部署环境中提供 DB_USER、DB_PASSWORD、MYSQL_ROOT_PASSWORD、JWT_SECRET、TLS_DIR。TLS_DIR 指向包含 fullchain.pem 和 privkey.pem 的证书目录。使用独立的数据库用户及不同的随机口令。

执行 `docker compose config --quiet` 后运行 `docker compose up -d`。MySQL 仅在首次初始化空数据卷时执行挂载的建表脚本。对已有卷请先备份、核对表结构并按需应用脚本。Nginx 将 HTTP 转到 HTTPS，托管前端并反向代理 /api。只发布 80、443，数据库与成果文件使用独立卷。
