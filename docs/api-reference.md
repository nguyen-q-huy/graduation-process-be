# Tham chiếu API

Mọi endpoint (trừ `/api/auth/**`) cần header `Authorization: Bearer <token>`.
Response luôn bọc trong `{ "status", "code", "message", "data" }`. Phần quy trình Flowable xem [flowable-guide.md](flowable-guide.md).

> **Chưa có phân quyền theo role**: ai có JWT hợp lệ cũng gọi được mọi endpoint.

## Phân trang

Các endpoint danh sách nhận chung các tham số:

| Tham số | Mặc định | Ghi chú |
|---|---|---|
| `page` | `1` | Bắt đầu từ 1 |
| `size` | `10` | Tối đa 100 |
| `sortBy` | tuỳ endpoint | Chỉ nhận field trong whitelist; field lạ thì dùng mặc định |
| `direction` | `desc` | `asc` hoặc `desc` |

`data` trả về dạng:

```json
{ "content": [ ... ], "page": 0, "size": 10, "totalElements": 42, "totalPages": 5, "first": true, "last": false }
```

Thứ tự luôn có sort phụ theo `id` nên các trang không bị lặp hoặc sót dòng.

## Auth — `/api/auth` (không cần token)

| Method | Path | Mô tả |
|---|---|---|
| POST | `/register` | Đăng ký `{username,email,fullName,password}` |
| POST | `/login` | `{username,password}` → `data.accessToken` |

## Users — `/api/users`

| Method | Path | Mô tả |
|---|---|---|
| GET | `/` | Danh sách. Lọc: `keyword` (email/họ tên), `status`, `departmentId`. Sort: `email`, `fullName`, `status`, `createdDate` |
| GET | `/me` | User đang đăng nhập |
| GET | `/{id}` | Chi tiết |
| PUT | `/{id}` | Cập nhật từng phần `{email,fullName,status,departmentId}` (field null thì giữ nguyên) |
| DELETE | `/{id}` | Xoá user cùng tài khoản đăng nhập, role, membership. **409** nếu user còn là SV/GVHD của đề tài hoặc đã có audit log |
| GET | `/{id}/roles` | Role của user |
| POST | `/{id}/roles/{roleId}` | Gán role (409 nếu đã có) |
| DELETE | `/{id}/roles/{roleId}` | Gỡ role |

## Departments — `/api/departments`

| Method | Path | Mô tả |
|---|---|---|
| POST | `/` | `{deptCode,deptName}` (409 nếu trùng `deptCode`) |
| GET | `/` | Danh sách. Lọc: `keyword`. Sort: `deptCode`, `deptName`, `createdDate` |
| GET | `/{id}` | Chi tiết |
| PUT | `/{id}` | Cập nhật từng phần |
| DELETE | `/{id}` | **409** nếu còn user thuộc khoa |

## Roles — `/api/roles`

| Method | Path | Mô tả |
|---|---|---|
| POST | `/` | `{roleCode,roleName}` (409 nếu trùng `roleCode`) |
| GET | `/` | Danh sách. Lọc: `keyword`. Sort: `roleCode`, `roleName`, `createdDate` |
| GET | `/{id}` | Chi tiết |
| PUT | `/{id}` | Cập nhật từng phần |
| DELETE | `/{id}` | Xoá role và các liên kết `user_roles` của nó |

## Theses — `/api/theses`

| Method | Path | Mô tả |
|---|---|---|
| POST | `/` | Tạo đề tài **và start quy trình**. Ghi audit log `START_PROCESS` |
| GET | `/` | Danh sách. Lọc: `keyword` (tiêu đề/mô tả), `studentId`, `lecturerId`, `status` (= `currentStatus`), `phaseId`. Sort: `title`, `currentStatus`, `phaseId`, `createdDate` |
| GET | `/{id}` | Chi tiết, gồm `currentStatus` |
| PUT | `/{id}` | Cập nhật từng phần `{title,description,lecturerId,phaseId}`. `currentStatus` không sửa được vì do Flowable quản lý |
| DELETE | `/{id}` | Xoá đề tài, dừng process đang chạy, xoá thành viên. Audit log được giữ lại |
| GET | `/{id}/tasks` | Task đang chờ |
| GET | `/{id}/history` | Các bước process đã/đang đi qua (`endTime` rỗng = đang chạy) |
| GET | `/{id}/audit-logs` | Audit log của đề tài, phân trang |
| GET | `/{id}/members` | Thành viên |
| POST | `/{id}/members/{userId}` | Thêm thành viên (409 nếu đã có) |
| DELETE | `/{id}/members/{userId}` | Gỡ thành viên |

## Tasks — `/api/tasks`

| Method | Path | Mô tả |
|---|---|---|
| GET | `/` | Task đang chờ. Lọc: `assignee`, `candidateGroup` |
| GET | `/{taskId}` | Chi tiết task |
| POST | `/{taskId}/claim?userId=` | Nhận task nhóm về cho user |
| POST | `/{taskId}/complete` | Hoàn tất task, body `{"variables":{...}}`. Cập nhật `currentStatus`, ghi audit log `COMPLETE_TASK` |

## Audit logs — `/api/audit-logs`

| Method | Path | Mô tả |
|---|---|---|
| POST | `/` | Ghi log thủ công `{processInstanceId,actorId,actionName,stepName,payload}`. `payload` phải là JSON hợp lệ, nếu không trả 400 `INVALID_PAYLOAD` |
| GET | `/` | Danh sách. Lọc: `processInstanceId`, `actorId`, `actionName`, `from`, `to` (ISO, ví dụ `2026-01-01T00:00:00`). Sort: `executionTime` (mặc định), `actionName`, `stepName`, `createdDate` |
| GET | `/{id}` | Chi tiết |

Audit log cũng được ghi tự động khi start process và khi complete task; `actor` là user đang đăng nhập.

## Mã lỗi thường gặp

| HTTP | `code` | Khi nào |
|---|---|---|
| 400 | `VALIDATION_ERROR` | Body sai định dạng |
| 400 | `INVALID_PAYLOAD` | Payload audit log không phải JSON |
| 404 | `RESOURCE_NOT_FOUND` | Không tìm thấy user, khoa, role, đề tài, task... |
| 409 | `DATA_EXISTED` | Trùng mã/email, gán trùng role, thêm trùng thành viên |
| 409 | `DATA_CONFLICT` | Xoá bản ghi còn được tham chiếu |
| 500 | `INTERNAL_SERVER_ERROR` | Lỗi khác, ví dụ thiếu biến process khi complete task |

## Lưu ý

- `created_date` / `last_modified_date` hiện luôn rỗng vì `@EnableJpaAuditing` đang bị comment trong `config/JpaConfig.java`. Sort `createdDate` vì vậy chưa có ý nghĩa cho tới khi bật auditing.
- `POST /api/users` tạo user **không có tài khoản đăng nhập**. Muốn có tài khoản dùng `POST /api/auth/register`.
