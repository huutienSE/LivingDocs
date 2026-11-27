# LIV-122 · Kế hoạch tích hợp JWT dịch vụ

S01 đã có API cấp JWT dịch vụ (Service JWT), ký RS256, hiệu lực 60 giây và công bố bộ khóa công khai (JWKS). S02 xác minh chữ ký và các ràng buộc do S01 ký trước khi chạy nghiệp vụ. Hai API nội bộ áp dụng hồ sơ S01 hiện có gồm `iss`, `sub`, `aud`, `token_use`, `operation`, `http_method`, `http_path`, `tenant_id`, `workspace_id`, `repository_connection_id`, `iat`, `nbf`, `exp` và `jti`.

| Lát cắt | Luồng và điểm quan sát | Bằng chứng để chốt |
| --- | --- | --- |
| 1. Tra SHA qua API-069 | S03 xin JWT từ S01 → S02 xác minh JWKS và quyền `source:resolve` → tra đúng phạm vi → đọc đầu nguồn. | HTTP trả `SOURCE_RESOLVED` với SHA đúng. Mã sai hoặc hết hạn trả 401, lời gọi sai tuyến hoặc ID kết nối sai trả 403. |
| 2. Xác minh SHA qua API-070 | S04 xin JWT → S02 xác minh quyền `source:validate` → đối chiếu cấu hình và SHA → ghi quan sát rồi trả bằng chứng. | SHA hiện hành trả `PASS/CURRENT`. SHA cũ trả 409, đích không tồn tại trả 404, nguồn không xác minh được trả 503. Mã hết hạn trong lúc chờ phải dừng ghi hoặc cấp bằng chứng tùy điểm phát hiện. |
| 3. Nghiệm thu môi trường | S01 cấp JWT thật → kiểm HTTPS nội bộ → S02 gọi GitHub App và PostgreSQL thật → đối chiếu hợp đồng và ghi bằng chứng tái lập. | Ghi commit, cấu hình, kết quả từng ca đúng/sai, nguồn đổi từ A sang B và đo thời gian toàn tuyến theo HLD §10.5. Ghi rõ ca bị chặn hoặc chưa chạy. |

Mỗi lát cắt có một commit cục bộ sau khi kiểm thử. Ca gọi S01 thật cần bộ đăng ký workload S03/S04, cấu hình TLS và kết nối kho đã cấp quyền truy cập. Không ghi khóa riêng, JWT hay mật khẩu vào kết quả kiểm thử.

## Chạy lại kiểm thử tích hợp

1. Dùng PostgreSQL thử nghiệm riêng, áp dụng Flyway V1–V3 cho S02 và nạp kết nối thật theo [hướng dẫn dữ liệu thử GitHub](LIV-122-Kiem-thu-GitHub-that.md). Đăng ký workload `s03` cho `source:resolve` và `s04` cho `source:validate` ở S01.
2. Chạy S01 và S02 bằng HTTPS với chứng chỉ khớp tên máy chủ. Đặt `LIVINGDOCS_SOURCE_SERVICE_JWKS_URI` thành URL HTTPS `/.well-known/jwks.json` của S01, và cấu hình JVM của S02 tin CA ký chứng chỉ S01. Mặc định S02 tin issuer `urn:livingdocs:s01`. Để trống JWKS URI sẽ giữ chế độ từ chối.
3. Từ thư mục gốc, chạy lệnh dưới đây. Thay giá trị SHA bằng đầu nguồn kiểm trực tiếp trên GitHub. Script hỏi mật khẩu thử nghiệm của các workload và ghi bằng chứng đã lọc. Tùy chọn `--ca-file` chỉ cần khi CA chưa có trong chuỗi tin cậy của Python.

```powershell
python scripts/verify_liv122.py `
  --s01 https://127.0.0.1:18481 --s02 https://127.0.0.1:18482 `
  --ca-file 'C:/path/to/local-ca.pem' `
  --tenant 12200000-0000-4000-8000-000000000001 `
  --workspace 12200000-0000-4000-8000-000000000002 `
  --connection 12200000-0000-4000-8000-000000000004 `
  --expected-sha '<SHA-hien-hanh-tu-GitHub>' `
  --samples 5 --output backend/repository-integration-service/target/liv122-evidence.json
```

Khi đầu nguồn đã thực sự chuyển từ A sang B, chạy lại với `--expected-sha B --previous-sha A` từ bằng chứng lần trước. Script kiểm cả hai API từ chối A. Đối chiếu V3 để xác nhận B và `sourceRevision` mới. Để kiểm 503, chuẩn bị một kết nối thử riêng không có khóa App dùng được rồi truyền `--unavailable-connection` và `--unavailable-config-revision` của kết nối đó.

## Bằng chứng kiểm thử cục bộ ngày 27/11/2026

- S01 và S02 chạy trên HTTPS với chứng chỉ thử được kiểm tra, PostgreSQL 17 dùng dữ liệu thử riêng. S01 cấp mã qua API thực cho S03/S04 thử nghiệm. S02 đọc nhánh `refs/heads/main` qua GitHub App thật và trả SHA `351ee46328288729148635e218491be161767f77`. API-070 trả `PASS/CURRENT` trong 5 lượt. PostgreSQL ghi `PRESENT`, `sourceRevision=1` và không ghi đầu nguồn cho kết nối thử thiếu khóa.
- Cả hai API trả 403 khi dùng mã sai thao tác, 404 khi sai workspace hoặc đích nhánh, 409 khi SHA kỳ vọng khác đầu nguồn và 503 cho kết nối thử thiếu khóa. Mã tương quan và tiêu đề `Cache-Control: no-store` được kiểm trên các phản hồi S02.
- Độ trễ HTTP cục bộ của lượt 5 mẫu trên gói S02 cuối cùng có p50/p95 khoảng 1,42/3,27 giây cho API-069 và 1,22/1,65 giây cho API-070. Đây là phép đo tuần tự của máy gọi, chưa đủ để chốt ngân sách thời gian, tải hay phân vị vận hành.
- Còn mở ca đổi đầu nguồn thực A→B, kiểm thử PR/fork bằng fixture thật, kiểm thử từ tiến trình S03/S04 và phép đo theo từng chặng với tải và lỗi theo HLD §10.5. Hai tuyến vẫn mang trạng thái `INTERNAL_CANDIDATE` và không được đưa qua Gateway công khai.

[Bàn giao JWT từ S01](../authorization/LIV-138-pr2-service-jwt-fresh-authorization.md) · [Hợp đồng OpenAPI S02](../../../contracts/openapi/s02-repository.yaml)

## Bằng chứng nhánh test2 ngày 27/11/2026

GitHub xác nhận nhánh `test2` có đầu nguồn `4eaae721457b47fe04dc3cadc095b5f1b448a1c9` (B), với commit cha `351ee46328288729148635e218491be161767f77` (A). S01 và S02 chạy HTTPS trên môi trường thử nghiệm biệt lập, S01 cấp JWT thật và S02 dùng GitHub App đọc kho `TienTuiTeen1405/livingdocs-s02-test`.

- Ba lượt đọc/xác minh B qua API-069/070 đạt `SOURCE_RESOLVED` và `PASS/CURRENT`.
- API-069 với `explicitSha=A` và API-070 với `boundHeadSha=A` đều trả `409 STALE_SHA`.
- Ca sai thao tác hoặc ID kết nối trả 403; sai workspace hoặc nhánh không được theo dõi trả 404.
- V3 ghi `refs/heads/test2`, `PRESENT`, SHA B, `sourceRevision=1`. Bằng chứng đã lọc của lượt chạy nằm trong `backend/repository-integration-service/target/liv122-test2/evidence.json`.

S02 chưa ghi nhận A trên chính `test2` trước khi người dùng tạo commit B. Vì vậy lượt này chứng minh SHA cũ thực bị từ chối và SHA mới được chấp nhận. Phép kiểm tăng phiên bản qua thay đổi thực còn cần một commit tiếp theo trên `test2`, lấy B vừa ghi làm mốc và đối chiếu quan sát sau thay đổi với `sourceRevision=1`.

## Hoàn tất kiểm thử chuyển đầu nguồn test2 ngày 27/11/2026

Sau khi S02 đã quan sát B với `sourceRevision=1`, người dùng tạo commit mới trên chính `test2`. GitHub xác nhận đầu nguồn mới C là `b26ba429a0a51e070ee7056876851d8cd30c5e81`, có commit cha B `4eaae721457b47fe04dc3cadc095b5f1b448a1c9`.

- Ba lượt API-069 trả C và API-070 trả `PASS/CURRENT` với C, dùng JWT do S01 cấp qua HTTPS và GitHub App thật.
- Gửi B cho `explicitSha` của API-069 và `boundHeadSha` của API-070 đều nhận `409 STALE_SHA`.
- PostgreSQL trước lượt gọi vẫn giữ B với `sourceRevision=1`; sau lượt gọi giữ C với `sourceRevision=2`. Các lượt đọc/xác minh cùng C tiếp tục trả phiên bản 2.
- Sai thao tác hoặc ID kết nối vẫn trả 403, sai workspace hoặc nhánh không theo dõi trả 404. Ca nguồn không khả dụng không chạy lại trong lượt này.
- Bằng chứng đã lọc nằm tại `backend/repository-integration-service/target/liv122-test2/transition-evidence.json`. Lượt này hoàn tất ca thay đổi đầu nguồn thực trên một đích đã được S02 quan sát trước thay đổi. Các ca PR/fork, đo thời gian đầy đủ và bàn giao S03/S04 vẫn theo phạm vi mở của kế hoạch.

## Bằng chứng PR và nhánh xóa/phục hồi ngày 27/11/2026

Môi trường vẫn là S01/S02 qua HTTPS, PostgreSQL 17 biệt lập và GitHub App thật với kho `TienTuiTeen1405/livingdocs-s02-test`. GitHub xác nhận [PR #1](https://github.com/TienTuiTeen1405/livingdocs-s02-test/pull/1) thuộc cùng kho, đã merge, có SHA đầu PR `4a15cb6bf9d9b523e169addb13f1a77b4fe8b51c` và SHA merge khác `da8fa82ba4f5d4d0cc3fec5a114af4c445b58216`. Theo hợp đồng hiện tại, PR đã merge vẫn có thể đọc đầu nguồn nếu GitHub còn trả đủ danh tính và ref.

- Hai lượt API-069/070 cho `targetKind=PR`, `targetRef=1` trả đúng SHA đầu PR và `PASS/CURRENT`; V3 ghi `PRESENT`, `sourceRevision=1`. SHA kỳ vọng khác trả `409 STALE_SHA`; sai thao tác/ID kết nối trả 403 và sai workspace trả 404. Bằng chứng đã lọc: `backend/repository-integration-service/target/liv122-test2/pr1-evidence.json`.
- Tạo nhánh thử riêng [`codex/liv122-head-slash`](https://github.com/TienTuiTeen1405/livingdocs-s02-test/tree/codex/liv122-head-slash) từ commit `4a15cb6…`, khai báo theo dõi trong PostgreSQL thử. Hai lượt API-069/070 trả đúng SHA và `PASS/CURRENT`; V3 ghi `PRESENT`, `sourceRevision=1`. Bằng chứng: `target/liv122-test2/slash-branch-evidence.json` của S02.
- Xóa chính nhánh thử đó trên GitHub. API-069 trả `404 UNKNOWN_REF`, V3 ghi `ABSENT`, SHA trống và tăng `sourceRevision` từ 1 lên 2. API-070 với `configRevision=v1:5:1` cũng trả `404 UNKNOWN_REF`. Lần đầu dùng nhầm revision cũ `v1:4:1` nên nhận `409` trước khi chạy lại; thêm nhánh theo dõi đã tăng revision cấu hình kết nối từ 4 lên 5.
- Khôi phục nhánh bằng nút Restore của GitHub, vẫn trỏ commit `4a15cb6…`. Hai lượt API-069/070 lại trả SHA đó và `PASS/CURRENT`; V3 chuyển `ABSENT → PRESENT`, `sourceRevision=3`. Bằng chứng: `target/liv122-test2/restored-branch-evidence.json` của S02.

Các kết quả này hoàn tất ca PR cùng kho có SHA head khác SHA merge, nhánh chứa dấu `/`, nhánh thật bị xóa và phục hồi. Chưa kiểm PR từ fork, các lỗi upstream/quyền bị thu hồi, toàn bộ ngân sách thời gian hay tiến trình tiêu thụ S03/S04 thật. Không có commit mã dự án nào được push trong lượt kiểm thử này.
