# Hướng dẫn quy trình tốt nghiệp (Flowable)

Quy trình **không** nằm trong file BPMN cố định. Admin định nghĩa các bước (template) trong DB, khi công bố (publish) hệ thống tự sinh BPMN và deploy lên Flowable. Mỗi đợt ĐATN được gán một template đã công bố.

## 1. Chạy app

Yêu cầu:
- **JDK 21** (JDK thấp hơn sẽ lỗi `release version 21 not supported`).
- **PostgreSQL 16**: `docker compose up -d` (host port `5433`, db `graduation_process`, user/password `postgres`).
- Biến môi trường: `JWT_SECRET` (bắt buộc), `APP_BOOTSTRAP_PASSWORD` (lần chạy đầu, tạo `admin`, tối thiểu 6 ký tự). Có thể đặt trong `.local.properties` (gitignored) và chạy từ thư mục `graduation-process-be`.
- `APP_SEED_DEMO=true` để tạo dữ liệu demo (`khoa`, `lecturer`, `lecturer2`, `student`..`student4`).

```bash
./mvnw spring-boot:run
```

Lần chạy đầu:
- Hibernate (`ddl-auto=update`) tạo bảng của app, Flowable tự tạo bảng `ACT_*`.
- `DataInitializer` chạy `seed_rbac_and_menus.sql` (idempotent, có versioning qua `app_seed_versions`): tạo role, permission, menu, bảng quy trình và template mẫu `core-template-v1` (trạng thái `DRAFT`).
- Không có file `*.bpmn20.xml` nào trong `src/main/resources`; definition chỉ xuất hiện sau khi publish một template.

> Nếu DB còn schema cũ (id kiểu số tự tăng) sẽ lỗi `identity column type must be smallint, integer, or bigint`. Id hiện là UUID (`varchar(36)`); cần xoá schema rồi để app tạo lại.

## 2. Mô hình quy trình

### Bảng liên quan

| Bảng | Vai trò |
|---|---|
| `workflow_templates` | Một phiên bản quy trình: `status` = `DRAFT` / `PUBLISHED`, `process_definition_id` (id Flowable sau khi publish) |
| `workflow_steps` | Các bước của template: `step_key`, `label`, `sort_order`, `kind`, `assignee_role`, `due_days` |
| `thesis_rounds` | Đợt ĐATN, cột `workflow_definition_id` trỏ tới definition đã gán |
| `round_step_windows` | Khung mở/đóng cho từng bước `SUBMIT` của đợt |
| `thesis_submissions` | Hồ sơ sinh viên nộp (`content`, `attachment_url`) |
| `thesis_feedback` | Kết quả duyệt/nhận xét của từng bước `REVIEW` |

### Loại bước (`kind`) và người làm (`assignee_role`)

| `kind` | Ý nghĩa | Khi complete task |
|---|---|---|
| `SUBMIT` | Người dùng nộp hồ sơ | Bắt buộc `variables.content`; tuỳ chọn `attachmentUrl`. Ghi vào `thesis_submissions` |
| `REVIEW` | Duyệt / yêu cầu sửa | Bắt buộc `variables.approved` (boolean). Nếu `false` thì bắt buộc `comment`. Ghi vào `thesis_feedback` |
| `TASK` | Việc thường (ví dụ bảo vệ) | Không yêu cầu biến |

| `assignee_role` | Gán task cho |
|---|---|
| `STUDENT` | `candidateUsers` = biến `studentIds` (tất cả thành viên nhóm) |
| `LECTURER` | `assignee` = biến `lecturerId` (GVHD của đề tài) |
| `FACULTY_STAFF`, `COMMITTEE` | `candidateGroups` = đúng mã role đó |

### Quy tắc khi sửa bước (`replaceSteps`)
- Chỉ sửa được template `DRAFT`. Muốn đổi bản đã công bố thì tạo bản nháp mới (sao chép từ bản cũ).
- Tối thiểu 2, tối đa 30 bước.
- Bước 1 phải là `submitProposal` (`SUBMIT`, `STUDENT`); bước 2 phải là `REVIEW` bởi `FACULTY_STAFF`.
- `step_key` khớp `[A-Za-z][A-Za-z0-9_]{1,59}`, `label` không rỗng, `due_days` ≥ 0.
- Bước `REVIEW` cần có ít nhất một bước `SUBMIT` đứng trước.

### BPMN được sinh ra như thế nào (`CoreWorkflowService.buildBpmn`)
- Mỗi bước thành một `userTask`, gắn listener `coreTaskDeadlineListener` (event `create`) để đặt hạn từ `due_days`.
- Bước `REVIEW` có thêm `exclusiveGateway`: `approved == true` đi tiếp bước kế; `approved == false` quay lại bước `SUBMIT` gần nhất phía trước.
- Bước cuối nối tới `end`. Luồng `start → bước 2` bỏ qua bước 1.
- Process key = `graduation_<templateId bỏ dấu '-'>`. Mỗi lần publish tạo một deployment mới; đợt đang chạy giữ definition cũ.

### Template mẫu `core-template-v1`

```
1 submitProposal       Nộp đề cương                 SUBMIT  STUDENT
2 reviewProposal       Khoa duyệt đề cương          REVIEW  FACULTY_STAFF  (5 ngày)
3 midtermReport        Báo cáo giữa kỳ với GVHD     SUBMIT  STUDENT
4 reviewMidterm        GVHD nhận xét giữa kỳ        REVIEW  LECTURER       (5 ngày)
5 finalReport          Nộp báo cáo cuối             SUBMIT  STUDENT
6 similarityCheck      Kiểm tra trùng lắp           REVIEW  FACULTY_STAFF  (3 ngày)
7 defense              Bảo vệ đồ án                 TASK    COMMITTEE
8 finalCorrection      Hiệu chỉnh sau bảo vệ        SUBMIT  STUDENT
9 advisorFinalReview   GVHD xác nhận hoàn thành     REVIEW  LECTURER       (5 ngày)
```

## 3. Vòng đời một đề tài

1. **Đăng ký** (`POST /api/theses`): sinh viên tạo đề tài, `currentStatus = PENDING_SUPERVISOR`. Chưa có process. Kiểm tra: đợt đang `active`, trong thời gian đăng ký, GVHD đã tham gia đợt, sinh viên chưa đăng ký/không nằm trong nhóm khác. Có thể thêm `partnerStudentId` (nhóm tối đa 2 sinh viên).
2. **GVHD xác nhận** (`POST /api/theses/{id}/guidance-confirmation`, `{"approved","comment"}`), chỉ GVHD được chọn.
   - Từ chối (cần `comment`): `currentStatus = GUIDANCE_REJECTED`. Sinh viên gửi lại bằng `POST /api/theses/{id}/registration-retry` (`{"title","lecturerId"}`), trở về `PENDING_SUPERVISOR`.
   - Đồng ý: start process từ definition của đợt (`thesis_rounds.workflow_definition_id`) với các biến `thesisId`, `studentId`, `studentIds`, `studentEmail`, `lecturerId`, `guidanceConfirmed`. Vì đề cương được duyệt ngoài hệ thống nên process được **nhảy thẳng tới bước thứ 3** (offset 2) bằng `changeActivityState`, không tạo bản duyệt giả.
3. **Làm các task**: lấy task, complete theo `kind` ở mục 2. Sau mỗi lần complete, `Thesis.currentStatus` = `taskDefinitionKey` của task đang chờ, hoặc `COMPLETED` khi process kết thúc.
4. Hành động quan trọng được ghi vào audit log (`CONFIRM_GUIDANCE`, `COMPLETE_TASK`).

> `POST /api/theses/{id}/proposal` luôn trả lỗi: đề cương được trao đổi ngoài hệ thống.

### Quyền xử lý task
- ADMIN thấy/làm mọi task.
- Task có `assignee` (bước `LECTURER`): chỉ đúng người đó.
- Task nhóm: người dùng phải có role tương ứng (`FACULTY_STAFF`, `COMMITTEE`, ...) trong `user_roles`, hoặc role gắn với đúng đợt (`thesis_round_id`) hoặc toàn cục (`NULL`). Task `STUDENT` dành cho thành viên trong `studentIds`.
- Khung mở/đóng (`round_step_windows`) áp cho các bước `SUBMIT`, trừ `submitProposal`. Ngoài khung sẽ lỗi "Biểu mẫu bước này chưa mở hoặc đã hết hạn".

## 4. API

Mọi endpoint (trừ `/api/auth/login`, `/api/auth/register`) cần `Authorization: Bearer <token>`. Response: `{ "status", "code", "message", "data" }`.

### Cấu hình quy trình: `/api/core` (hầu hết chỉ ADMIN)

| Method | Path | Mô tả |
|---|---|---|
| GET/POST | `/years`, `/semesters` | Năm học, học kỳ (mỗi học kỳ chỉ có một đợt) |
| GET/POST/PUT | `/rounds`, `/rounds/{id}` | Đợt ĐATN, mốc đăng ký |
| GET/POST/DELETE | `/rounds/{id}/lecturers[/{lecturerId}]` | Giảng viên tham gia đợt |
| GET/PUT | `/rounds/{id}/windows` | Khung mở/đóng cho các bước `SUBMIT` |
| GET | `/templates`, `/templates/{id}/steps` | Danh sách template, các bước |
| POST | `/templates` | Tạo bản nháp `{name, sourceId?}` (sao chép bước từ `sourceId`) |
| PUT | `/templates/{id}/steps` | Thay toàn bộ bước `[{key,label,kind,role,dueDays}]` |
| POST | `/templates/{id}/publish` | Sinh BPMN và deploy, trả `processDefinitionId` |
| PUT | `/rounds/{id}/workflow` | Gán template đã công bố cho đợt `{templateId}` |
| GET | `/overdue` | Task quá hạn (ADMIN, FACULTY_STAFF) |

### Đề tài và task

| Method | Path | Mô tả |
|---|---|---|
| POST | `/api/theses` | Đăng ký đề tài (chỉ sinh viên, cho chính mình) |
| POST | `/api/theses/{id}/guidance-confirmation` | GVHD đồng ý/từ chối, start process khi đồng ý |
| POST | `/api/theses/{id}/registration-retry` | Sinh viên gửi lại đăng ký bị từ chối |
| GET | `/api/theses`, `/api/theses/{id}` | Danh sách, chi tiết (có `currentStatus`) |
| GET | `/api/theses/{id}/tasks` | Task đang chờ của đề tài |
| GET | `/api/theses/{id}/submissions`, `/feedback`, `/history`, `/audit-logs`, `/members` | Hồ sơ nộp, nhận xét, lịch sử, nhật ký, thành viên |
| GET | `/api/tasks?assignee=&candidateGroup=` | Task của tôi (không tham số) hoặc theo người/nhóm |
| GET | `/api/tasks/{taskId}` | Chi tiết task (có `kind`, `dueDate`) |
| POST | `/api/tasks/{taskId}/claim` | Nhận task nhóm (chỉ cho chính mình) |
| POST | `/api/tasks/{taskId}/complete` | Hoàn tất task, body `{"variables": {...}}` |

Ví dụ `variables`:
- Bước `SUBMIT`: `{"content":"Link/nội dung","attachmentUrl":"https://..."}`
- Bước `REVIEW`: `{"approved":false,"comment":"Sửa lại mục 2"}`

## 5. Sửa file nào

| Muốn làm | Sửa |
|---|---|
| Đổi/thêm/bớt bước, người làm, hạn xử lý | Dùng API `/api/core/templates` (tạo nháp, sửa bước, publish, gán cho đợt). Không sửa file XML |
| Template mặc định khi khởi tạo DB | `src/main/resources/seed_rbac_and_menus.sql` (khối `core-template-v1`) |
| Cách sinh BPMN (gateway, quay lại, gán người làm) | `service/CoreWorkflowService.java` (`buildBpmn`, `replaceSteps`) |
| Hạn xử lý task | `service/CoreTaskDeadlineListener.java` |
| Start process, xác nhận hướng dẫn, kiểm tra hồ sơ khi complete, cập nhật `currentStatus` | `service/impl/ThesisProcessServiceImpl.java` |
| Quyền truy cập task/đề tài | `ThesisProcessServiceImpl` (`canAccessTask`, `authorizeThesis`) |
| Endpoint | `controller/ThesisController.java`, `TaskController.java`, `CoreWorkflowController.java` |
| Cấu hình Flowable | `application.properties` (`flowable.*`) |

> Sửa template đã công bố không ảnh hưởng đề tài đang chạy: mỗi đề tài giữ definition lúc start. Muốn áp dụng bản mới, tạo bản nháp, publish rồi gán lại cho đợt (chỉ ảnh hưởng đề tài start sau đó).

## 6. Việc còn lại
- Gửi email thật khi yêu cầu sửa (hiện chưa có; `NotificationService` đã bị gỡ vì không còn nơi gọi).
- Upload file: hiện chỉ lưu `attachmentUrl`/`content`, chưa có nơi lưu file.
- `CompleteTaskRequest` còn javadoc cũ nhắc `proposalApproved`/`plagiarismPassed`, cần cập nhật thành `content`/`approved`/`comment`.
- `docs/api-reference.md` còn nội dung cũ (DB `5432`, "không kiểm tra quyền"), nên viết lại tương tự.
