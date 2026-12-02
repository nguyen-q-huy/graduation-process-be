# Hướng dẫn kiểm tra trạng thái đề tài

`Thesis.currentStatus` cho biết đề tài đang ở giai đoạn nào của quy trình. Giá trị này là `taskDefinitionKey` (id của user task trong file BPMN) của task đang chờ, hoặc `COMPLETED` khi quy trình đã kết thúc. Xem luồng đầy đủ ở [flowable-guide.md](flowable-guide.md).

## 1. Bảng trạng thái

| `currentStatus` | Giai đoạn | Ai phải làm | Bước tiếp theo |
|---|---|---|---|
| `submitProposal` | Sinh viên nộp đề cương | Sinh viên | → `facultyReviewProposal` |
| `facultyReviewProposal` | Khoa kiểm duyệt đề cương | Nhóm `FACULTY` | `proposalApproved=true` → `submitMidtermReport`; `false` → gửi email, sang `reviseProposal` |
| `reviseProposal` | Đề cương bị trả về, chờ sinh viên chỉnh sửa | Sinh viên | → `facultyReviewProposal` |
| `submitMidtermReport` | Nộp báo cáo giữa kỳ | Sinh viên | → `submitFinalReport` |
| `submitFinalReport` | Nộp báo cáo cuối kỳ | Sinh viên | → `plagiarismCheck` |
| `plagiarismCheck` | Kiểm tra trùng lặp | Nhóm `FACULTY` | `plagiarismPassed=true` → `defense`; `false` → gửi email, sang `reviseFinalReport` |
| `reviseFinalReport` | Báo cáo bị trả về, chờ sinh viên chỉnh sửa | Sinh viên | → `plagiarismCheck` |
| `defense` | Bảo vệ trước hội đồng | Nhóm `COUNCIL` | → `COMPLETED` |
| `COMPLETED` | Quy trình kết thúc | Không ai | — |

Hai trạng thái `reviseProposal` và `reviseFinalReport` nghĩa là **bị trả về**: đề tài đang chờ sinh viên sửa, không phải chờ Khoa.

## 2. Kiểm tra qua API

Cần header `Authorization: Bearer <token>`.

```bash
# Trạng thái hiện tại
curl http://localhost:8080/api/theses/<thesisId> -H "$A"
# -> data.currentStatus

# Task đang chờ của đề tài (id task, tên, người được giao)
curl http://localhost:8080/api/theses/<thesisId>/tasks -H "$A"

# Tất cả task đang chờ của một sinh viên
curl "http://localhost:8080/api/tasks?assignee=<userId>" -H "$A"

# Tất cả task đang chờ của Khoa hoặc Hội đồng
curl "http://localhost:8080/api/tasks?candidateGroup=FACULTY" -H "$A"
curl "http://localhost:8080/api/tasks?candidateGroup=COUNCIL" -H "$A"
```

Danh sách task trống và `currentStatus = COMPLETED` nghĩa là quy trình đã xong.

## 3. Kiểm tra trực tiếp trong database

Dùng khi cần tra cứu lịch sử hoặc khi `currentStatus` nghi ngờ lệch với Flowable.

**Đề tài và process instance của nó:**

```sql
SELECT id, title, current_status, process_instance_id FROM theses;
```

**Task đang chờ (nguồn sự thật của Flowable):**

```sql
SELECT task_def_key_, name_, assignee_, create_time_
FROM act_ru_task
WHERE proc_inst_id_ = '<process_instance_id>';
```

Nếu không có dòng nào thì quy trình đã kết thúc hoặc đã bị xoá.

**Lịch sử các bước đã đi qua** (thứ tự thời gian, gồm cả vòng lặp sửa):

```sql
SELECT act_id_, act_name_, act_type_, start_time_, end_time_
FROM act_hi_actinst
WHERE proc_inst_id_ = '<process_instance_id>'
ORDER BY start_time_;
```

Một dòng có `end_time_` rỗng là bước đang chạy.

**Các biến của process** (`feedback`, `proposalApproved`, `plagiarismPassed`, ...):

```sql
SELECT name_, text_, long_
FROM act_hi_varinst
WHERE proc_inst_id_ = '<process_instance_id>';
```

Biến kiểu boolean lưu trong `long_` (1 = true, 0 = false), kiểu chuỗi lưu trong `text_`.

## 4. Khi trạng thái có vẻ sai

| Hiện tượng | Nguyên nhân thường gặp |
|---|---|
| `currentStatus` là `null` | Thesis tạo trước khi tích hợp Flowable, chưa có `process_instance_id` |
| `currentStatus` khác với task trong `act_ru_task` | `currentStatus` chỉ cập nhật khi đi qua `createThesis` và `completeTask`. Task bị xử lý bằng đường khác (SQL, Flowable API trực tiếp) thì cột này không đổi |
| Complete task trả lỗi 500 `Unknown property used in expression` | Thiếu biến process, thường là `proposalApproved` hoặc `plagiarismPassed` khi complete task duyệt |
| Complete task trả lỗi 404 `Task not found` | Task đã được xử lý rồi, hoặc `taskId` sai. Lấy lại task từ `/api/theses/{id}/tasks` |
| Quy trình đứng ở một bước không có task | Service task (gửi email) bị lỗi giữa chừng; xem log app tìm `[EMAIL]` hoặc stack trace |

Tính đúng đắn của `currentStatus` được giữ bằng cách luôn complete task qua `POST /api/tasks/{taskId}/complete`, vì chính endpoint này cập nhật cột đó.
