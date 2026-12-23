# DocHarbor Backend

DocHarbor 的獨立後端專案，提供專案文件、版本、手冊導航、團隊協作（請假單、日報、值班、代理、問題追蹤）、環境與帳密管理 API。

技術棧為 Java 21、Spring Boot、Spring JDBC、Flyway 與 PostgreSQL；前端位於獨立專案 `doc-harbor-frontend`。

## 快速啟動（Docker Compose）

先安裝 Docker Desktop 或相容 Docker Engine／Compose。在專案根目錄執行：

```powershell
./scripts/Initialize-LocalSecrets.ps1
Copy-Item .env.example .env
docker compose up -d --build
```

後端預設監聽 `http://127.0.0.1:8088`，健康檢查端點為 `/health`、`/api/health/live` 與 `/api/health/ready`。

- PostgreSQL 資料卷預設為 `doc-harbor_uuid_postgres_data`，物件檔案資料卷預設為 `doc-harbor_uuid_objects`，可透過 `POSTGRES_VOLUME_NAME` 與 `OBJECTS_VOLUME_NAME` 覆寫。
- 密碼與加密金鑰位於忽略版控的 `deploy/secrets/`，初始化腳本不會覆寫既有金鑰。

## 與獨立前端（doc-harbor-frontend）連線

本專案預設透過前端 Nginx 反向代理對瀏覽器提供同源存取，因此後端以 `PUBLIC_ORIGIN`、`ALLOWED_HOSTS` 與 `TRUSTED_PROXY_CIDRS` 驗證來源與代理位址：

- **同機部署**：維持預設值即可（`BACKEND_BIND_ADDRESS=127.0.0.1`、`BACKEND_PORT=8088`、`PUBLIC_ORIGIN=http://localhost:5180`）。
- **跨機器部署**：
  1. 將 `BACKEND_BIND_ADDRESS` 改為後端內網介面 IP（或 `0.0.0.0`），並透過防火牆僅允許前端主機連線至 `8088`。
  2. 將 `PUBLIC_ORIGIN` 設為使用者瀏覽器實際開啟的前端位址（例如 `https://docs.company.local`）。
  3. 將 `ALLOWED_HOSTS` 設為允許的 Host 清單（例如 `docs.company.local`）。
  4. 將 `TRUSTED_PROXY_CIDRS` 設為前端 Nginx 主機的數字 IP 或 CIDR（例如 `10.0.1.10/32`），以便稽核正確記錄 `X-Real-IP`。

## 附加整合 Compose

- AI／SignalHarbor 整合：`docker compose -f compose.yaml -f deploy/compose.integrations.yaml up -d`
- 請假通知機器人網路：`docker compose -f compose.yaml -f deploy/compose.leave-bot.yaml up -d`

## 驗證與契約檢查

```powershell
./scripts/Test-Backend.ps1
node scripts/validate-contracts.mjs
node contracts/check-contracts.mjs
```

- PostgreSQL 整合測試：`./scripts/Test-Backend.ps1 -Postgres`（需提供隔離測試資料庫設定檔 `work/postgres-test.json`）。
- 手動備份與隔離復原演練：`./scripts/Backup-LocalInstance.ps1` 與 `./scripts/Test-ManualRecovery.ps1`。

## 文件

- [API 契約](contracts/openapi.yaml)
- [業務文件索引](openspec/README.md)
- [部署與操作](openspec/部署與操作.md)
