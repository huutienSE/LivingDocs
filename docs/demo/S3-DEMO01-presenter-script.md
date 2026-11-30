# S3-DEMO01 — Kịch bản trình bày Sprint Review

Dành cho buổi demo trực tiếp. Tài liệu kỹ thuật (clean-start, seed, harness) ở `S3-DEMO01-runbook.md`; **evidence chính thức là `report.md` của harness**, không phải lời nói trong buổi demo.

## 0. Nguyên tắc (đọc trước khi lên sân khấu)

1. **Chỉ nói "đã chạy" với phần có dòng PASS trong `report.md` của lần chạy chuẩn bị.** Phần BLOCKED/FAIL nói thẳng là chưa/không đạt — **không ứng biến, không mock, không dùng `demo-service-a/b`**.
2. Không bao giờ dựng state bằng cách sửa DB. Mọi thay đổi đi qua UI/API thật (guard ở backend mới có giá trị).
3. Ba người trong phòng: **Người trình bày** (nói + click UI), **Người vận hành** (chạy harness/lệnh, giữ terminal), **Người xác nhận** (ngoài đội — chạy lại độc lập, ký evidence; theo Test Strategy §9 *Validator* khác *Implementer*).
4. Nếu một bước hỏng giữa chừng: dừng, ghi nhận lỗi vào Jira Bug, chuyển sang bước tiếp theo **chỉ khi** nó không phụ thuộc bước hỏng. Không thử lại quá một lần trước khán giả.

## 1. Checklist T-60 phút

| ✔ | Việc | Lệnh / kỳ vọng |
|---|---|---|
| ☐ | Snapshot sạch | `bash tests/e2e/s3-demo/snapshot.sh` → exit 0 (không DIRTY); dán SHA vào slide đầu |
| ☐ | Clean-start từ DB trống | theo runbook §5; `docker compose down -v` trước |
| ☐ | Preflight | `bash tests/e2e/s3-demo/preflight.sh` → **exit 0** (nếu 1: nêu rõ route nào thiếu — đó là phần **không demo**) |
| ☐ | Seed | `node run.mjs seed` → `S3-DEMO-SEED` PASS |
| ☐ | Repository Connection | tạo tay qua UI, đặt `DEMO_REPOSITORY_CONNECTION_ID` |
| ☐ | **Chạy thử toàn bộ** | `node run.mjs run all` → ghi lại PASS/FAIL/BLOCKED; **reset seed** rồi mới demo thật |
| ☐ | Mở sẵn | UI `http://127.0.0.1:5173`, repo nguồn trên GitHub, `report.md` của lần chạy thử, terminal đã `cd tests/e2e/s3-demo` |
| ☐ | Dọn nhiễu | đóng tab thừa, ẩn token/secret trong terminal (`history -c`, không `echo` biến mật khẩu) |

## 2. Lộ trình trình bày (≈ 35 phút)

Cột **Cách trình bày**: **UI** = người trình bày click trên ứng dụng; **API** = người vận hành chạy lệnh/harness, chiếu terminal. Hiện **chưa có UI cho Publish và Audit** nên hai phần đó trình bày bằng API và **nói rõ điều đó**.

| # | Phút | Nội dung | Cách | Nói gì | **Không được nói** |
|---|---|---|---|---|---|
| 1 | 0–3 | Mục tiêu + snapshot | slide | "Đây là commit `<SHA>`, DB dựng từ trống, chưa dữ liệu nào được dựng tay." | "Đã hoàn chỉnh" |
| 2 | 3–8 | **A1–A3**: login, Developer tạo Draft và Submit; **Staff** thấy trong hàng chờ và PASS | UI (`/login` → `/review`) | Chỉ rõ state đổi `DRAFT → STAFF_REVIEW → MANAGER_APPROVAL`; mỗi lần đổi có ETag mới | — |
| 3 | 8–13 | **A4**: **Manager độc lập** mở hàng chờ duyệt, xem evidence, `FINAL_APPROVE` | UI (`/approval`) | Manager thấy Staff đã PASS, nhận xét, Source SHA; quyết định ghi kèm Source Commit SHA | Quyền của UI là quyền thật (quyền do **backend** quyết định, UI chỉ phản ánh) |
| 4 | 13–17 | **A5**: Source Check + Publish | API (harness) | "Publish hỏi S02 head SHA hiện tại; chỉ khớp mới được PUBLISHED." | "Có UI Publish" (chưa có) |
| 5 | 17–19 | **A6**: Export | API + GitHub | Mở **PR thật** trên GitHub do hệ thống tạo (branch + PR, **không** commit thẳng) | "Tự merge" (không — theo Repository Policy) |
| 6 | 19–22 | **A7/A8**: audit/history; khởi động lại toàn bộ rồi xem lại | API | Ai làm gì, vai trò nào, lúc nào; sau restart **dữ liệu còn nguyên** | "Có màn hình audit" (chưa có) |
| 7 | 22–26 | **B1–B3**: **No Self Approval** | UI + `report.md` | Người vừa tạo bản (đồng thời là Manager) bị chặn `403`; **state không đổi**; cùng bản đó Manager khác duyệt được → chặn là do *độc lập*, không do lỗi | "Owner có quyền duyệt" (**không**; B2) |
| 8 | 26–29 | **C**: stale SHA | API + GitHub | Đẩy commit mới lên branch → thử Approve/Publish → **bị chặn**, không export | Nội dung "AST/Drift" (thuộc Sprint 4 — LIV-127) |
| 9 | 29–32 | **E**: role bị thu hồi + S01 tắt | API | Owner thu hồi role Manager → cùng token cũ **vẫn bị chặn** `PERMISSION_REVOKED` (quyền kiểm tra tươi, không tin token); S01 tắt → **503, không duyệt được** (fail-closed) | Nếu E5 BLOCKED: "chưa chứng minh S01-down" |
| 10 | 32–35 | **D**: sai tenant/quyền; **limitations** + feedback | `report.md` | Đọc thẳng danh sách BLOCKED/FAIL và backlog đã tạo | Che giấu mục chưa đạt |

> Kịch bản E cần **Manager role tươi** từ S01 (`API-039`). Nếu preflight cho thấy S04 chưa gọi S01 (route/identity chưa nối), E2/E5 sẽ FAIL/BLOCKED — đó là **kết quả thật**, trình bày như vậy.

## 3. Phương án dự phòng

| Sự cố | Hành động |
|---|---|
| UI không lên / lỗi build | Chạy cùng bước bằng harness (`node run.mjs run A`), chiếu `report.md`. Nói rõ "bước này trình bày bằng API". |
| Một bước FAIL | Chụp `calls.jsonl` dòng liên quan, tạo Jira Bug ngay (Environment/Steps/Expected/Actual), **không** sửa nóng trước khán giả. |
| GitHub chậm/giới hạn API | Nêu rõ A6 và C bị ảnh hưởng; dùng evidence của lần chạy thử (đã có sẵn PR/SHA) và ghi chú "lần chạy thử ngày …". |
| Preflight exit 1 | Demo **chỉ** phần có route; liệt kê phần thiếu với Jira task phụ trách. Không demo phần còn lại bằng mock. |
| Hết thời gian | Bỏ **D** trước, sau đó **C**; **không bỏ B** (No Self Approval là tiêu chí nghiệm thu). |

## 4. Câu hỏi thường gặp và câu trả lời an toàn

| Câu hỏi | Trả lời |
|---|---|
| "AI có tham gia không?" | "Không trong luồng này. AI/Drift/AST thuộc Sprint 4; hôm nay chỉ governance." |
| "Sao không có màn hình Publish/Audit?" | "Chưa có; đã tạo backlog. Hôm nay trình bày qua API thật." |
| "Owner có duyệt được không?" | "Không. Owner quản trị tenant, không có quyền duyệt tài liệu; B2 chứng minh." |
| "Thu hồi role có hiệu lực ngay không?" | "Ở lần gọi kế tiếp — quyền kiểm tra lại khi ra quyết định (E2). Có khoảng trễ rất ngắn giữa lúc S01 xác nhận và lúc S04 ghi (không có transaction xuyên service) — đã nêu trong backlog." |
| "Chạy lại được không?" | "Người xác nhận ngoài đội đã chạy lại từ clone sạch theo runbook; evidence đính kèm." *(chỉ nói khi đúng)* |

## 5. Sau buổi demo (trong ngày)

1. Người xác nhận ký `report.md` (PASS/FAIL/BLOCKED, SHA snapshot) → đăng lên Confluence **05.3 Test Execution & Evidence**.
2. Cập nhật mục "Ma trận claim" và "Limitations" của runbook theo kết quả thật.
3. Tạo backlog từ `S3-DEMO01-backlog-import.csv` (kiểm tra trùng trước; liên kết LIV-102).
4. Mỗi FAIL → Jira Bug; sau fix → **retest**, giữ lịch sử FAIL → FIX → RETEST PASS (Test Strategy §8).
5. Cập nhật RAID Log (01.5) và Retrospective Sprint 3.
