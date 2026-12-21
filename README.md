# LivingDocs

**LivingDocs — Design and Implementation of an AI-Assisted Self-Updating Document System for Engineering Teams**

LivingDocs is an AI-assisted system designed to help engineering teams detect documentation drift, generate documentation from source code, and maintain documentation consistency as software evolves.

## Project Status

Core Release là đợt tích hợp trước Full MVP. Core bao gồm kết nối repository và đọc GitHub source, cấu hình tracked branches, quản trị tài liệu và template theo quyền, Staff Review, Manager Approval và Publish. Analysis và Drift hiển thị kết quả từ sự kiện. Nghiệm thu liên tục Golden Flow 2 vẫn là release gate.

Knowledge Search, linked-code index, Controlled Git Export, rollback tài liệu, resync/recheck thủ công, manual analysis trigger/replay và thao tác chỉnh drift policy nằm ngoài Core Release. Các API trong catalog có thể mô tả phạm vi Full MVP và các capability dự kiến.

## Project Management

- **Jira:** [LivingDocs (LIV)](https://huutiense25.atlassian.net/jira/software/projects/LIV)
- **Confluence:** [LivingDocs Project Knowledge Base](https://huutiense25.atlassian.net/wiki/spaces/LPKB)

## Repository

This repository serves as the shared source-code and technical implementation workspace for the LivingDocs project.

## Repository Structure

LivingDocs is organized as a monorepo with independently built services.

```text
LivingDocs/
├── backend/
├── ai-service/
├── frontend/
├── infrastructure/
├── contracts/
├── scripts/
├── tests/
├── docs/
├── .github/
├── .gitignore
├── README.md
└── LICENSE
```

### Directory Responsibilities

| Directory | Purpose |
|-----------|---------|
| `backend/` | S01 Identity, S02 Repository Integration, S03 Source Intelligence, and S04 Document Governance. |
| `ai-service/` | S05 AI runtime. |
| `frontend/` | Browser application. |
| `infrastructure/` | API Gateway, Docker Compose, and monitoring configuration. |
| `contracts/` | OpenAPI and event contracts. |
| `scripts/` | Contract validators and acceptance runners. |
| `tests/` | Cross-component integration, end-to-end, and performance tests. |
| `docs/` | Architecture decisions, database and operational documentation. |
| `.github/` | CI workflows and build configuration. |

### Architecture Status

- Gateway xác thực JWT. Các service kiểm tra quyền và phạm vi dữ liệu theo nghiệp vụ. Flyway quản lý schema PostgreSQL theo từng service.
- S01 quản lý Identity và quyền truy cập, S02 quản lý repository và source SHA, còn S04 quản lý trạng thái và lịch sử tài liệu.
- Xem các trạng thái API và hợp đồng sự kiện trong [`contracts/`](contracts/openapi/README.md). Quyết định kiến trúc của dự án được lưu trên Confluence.


## Quick Start — Integrated Flow 1

1. Cài Java 21, Docker Compose và Node.js. Từ `infrastructure/docker`, tạo `.env` từ `.env.example` nếu chưa có và cấu hình secret mounts ngoài repository. [Docker runbook](infrastructure/docker/README.md)
2. Khởi động PostgreSQL và Redis. Với database mới, chuẩn bị DB roles theo runbook trước khi khởi động S01, S02 và S04. Sau đó bật Gateway và kiểm tra health của từng service.
3. Kiểm tra Flyway đạt **S01 V21**, **S02 V14** và **S04 V19**. Với database hiện hữu, giữ volume và checksum migration, rồi dùng hướng dẫn nâng cấp tương ứng. [Backend và Flyway](backend/README.md)
4. Từ `frontend/`, chạy `npm ci` rồi `npm run dev` với Gateway đã cấu hình. Giữ cấu hình HTTPS khi dùng OAuth với GitHub hoặc Google.

Mỗi module Java có Maven Wrapper riêng. Chạy `./mvnw -B -ntp clean verify` trong thư mục module cần kiểm tra.

CI lưu kết quả đã lọc trong 30 ngày, gắn với SHA và lần chạy. Artifact giữ số lượng, tên ca kiểm thử và trạng thái. Log, payload HTTP và dữ liệu mẫu nằm ngoài artifact.
