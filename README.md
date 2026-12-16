# TeamPulse

课程小组项目进度风险预警与贡献分析系统。当前工程提供 Spring Boot 和 Vue 3 的开发基础，业务用例与数据库表待实现。

## 本地启动

用 IDEA 打开仓库根目录，使用 JDK 21 导入 Maven 工程。运行 `TeamPulseApplication` 或在 PowerShell 中执行 `.\mvnw.cmd spring-boot:run`。默认使用 dev，后端地址为 `http://127.0.0.1:8080/api`。

使用 Node.js 24，在 frontend 目录执行 `npm ci` 和 `npm run dev`，访问 `http://127.0.0.1:5173`。Vite 将 /api 请求原路径转发给后端。首页当前仅显示项目名称。受保护的 API 在缺少有效令牌时返回 401。

本机 MySQL 8.4 的默认目标为 localhost:3306/teampulse。请使用独立的开发数据库和账号。通过环境变量 DB_HOST、DB_PORT、DB_USER、DB_PASSWORD 提供连接信息。程序按需连接，关闭自动执行 SQL。开发环境的成果文件路径默认为用户目录下的 .teampulse/files，可通过 STORAGE_PATH 配置。

JWT_SECRET 使用不少于 32 字节的随机数据经 Base64 编码。开发环境未提供时每次启动生成临时密钥。演示环境须提供独立密钥。请将个人配置保存在环境变量中，避免提交凭据、令牌、私钥或成果文件。

## 结构与验证

前端位于 frontend。后端 src/main/java/org/example/teampulse 下的 api、application、domain、repository、infrastructure 分别对应接口、应用服务、领域、数据访问和基础设施。应用服务按账号权限、任务协作、项目监测、贡献评价、报告审计划分。登录签发、数据范围权限、成果读写和各业务事务后续按用例实现。

接口响应包含 code、message、data、timestamp。分页使用 pageNum、pageSize。接口时间使用 Asia/Shanghai 和 yyyy-MM-dd HH:mm:ss，内部计算与快照保留精确时点。

在根目录执行 `.\mvnw.cmd verify` 或 `mvn verify`。在 frontend 目录执行 `npm ci` 和 `npm run build`。后端测试使用随机本地端口，无需真实数据库。

## 课程演示环境

在独立环境完成上述两项构建。在根目录的本地 .env 文件或部署环境中提供 DB_USER、DB_PASSWORD、MYSQL_ROOT_PASSWORD、JWT_SECRET、TLS_DIR。TLS_DIR 指向专用证书目录，包含 fullchain.pem 和 privkey.pem。使用独立的数据库用户及不同的随机口令。

先运行 `docker compose config --quiet` 检查配置，然后运行 `docker compose up -d`。Nginx 将 HTTP 转到 HTTPS，托管前端并反向代理 /api。只有 80、443 对外发布。MySQL 8.4 与成果文件各使用单独的数据卷，浏览器仅能通过应用访问业务数据。
