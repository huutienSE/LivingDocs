# LIV-195 — Workspace Collections

## Phạm vi và luồng nghiệp vụ

| API | Quyền và kết quả |
| --- | --- |
| API-131 GET `/api/v1/workspaces/{workspaceId}/collections` | Thành viên đang hoạt động trong đúng Workspace. S04 đọc mới API-038, lọc theo Tenant và Workspace rồi trả trang Collection ACTIVE. Mặc định `page=0&size=20`, tối đa 100 mục mỗi trang. |
| API-132 POST cùng path | S04 xác minh membership qua API-038 và gọi API-039 với action `COLLECTION_CREATE` ở scope Workspace. S01 chỉ cấp action này cho Technical Lead có quyền đang hoạt động. Request chỉ có `{"name":"Engineering"}`. Tên được trim, dài 1–255 ký tự. |

S01 V20 bổ sung quyền, tăng revision và ghi audit catalog. S04 V13 giới hạn tên ACTIVE duy nhất trong Tenant/Workspace theo tên chuẩn hóa. Một thao tác SQL trong transaction ghi cả Collection và audit. Tên trùng khi tạo đồng thời trả 409 cho request thua và chỉ có một audit. Runtime chỉ được insert bảng audit, qua FORCE RLS. Các API cũ giữ repository scope của chúng. API-133 và Template Management nằm ngoài phần này.

## Newman trên stack local

Sau khi S01 V20 và S04 V13 healthy, tạo environment từ hai actor của cùng Workspace có quyền khác nhau. Hoặc dùng Platform Admin hiện có để tạo Tenant thử mới qua API, không dùng SQL seed.

```bash
cd /Users/huutien/.codex/worktrees/LIV-195-collections/LivingDocs
python3 tests/postman/setup-liv195-collections-env.py --provision-fixture
```

Nhập email và mật khẩu trực tiếp trong Terminal. Mật khẩu Admin không được ghi vào file. Helper in đường dẫn environment riêng mode 0600. Fixture mới cần được đưa vào đúng Tenant allowlist của workload S04 trong registry local đang mount tại `/run/secrets/s01_workloads.json`. Cấu hình đó cần operation `authorization:evaluate` và audience `livingdocs-s01-internal`. Chỉ thêm đúng Tenant ID thử, giữ nguyên các mục khác. Dùng environment mới khi token hết hạn hoặc cần tạo thêm Collection.

```bash
printf 'Đường dẫn PRIVATE.postman_environment.json: '
read -r liv195_env
npx --offline newman@6.2.3 run tests/postman/liv195-workspace-collections.postman_collection.json \
  --environment "$liv195_env" --bail --reporters cli
```

Collection được tạo qua API và được đọc lại qua API-131. Đối chiếu audit bằng SQL chỉ đọc theo Collection ID và correlation ID. Giữ file private ngoài Git/Postman Cloud. Nghiệp vụ GitHub, Document Draft, Staff và Manager vẫn cần repository binding và grant thật.
