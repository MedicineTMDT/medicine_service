# Medicine API — tài liệu API

Tài liệu này được tổng hợp từ các controller, DTO và cấu hình bảo mật hiện tại trong `src/main/java`. Khi có khác biệt, mã nguồn là chuẩn cuối cùng. API chạy mặc định tại `http://localhost:8080`; tiền tố REST là `/api/v1`.

## Quy ước chung

- JSON dùng `Content-Type: application/json`; tải ảnh dùng `multipart/form-data`.
- Các API trả `APIResponse<T>` có dạng `{ "code": 1000, "message": "...", "result": ... }`. `message` và `result` có thể vắng mặt. Một số controller trả trực tiếp entity, projection, `Page<T>` hoặc danh sách, không bọc `APIResponse`.
- Phân trang theo Spring `Pageable`: `page` (mặc định 0), `size` (mặc định 20), `sort` (ví dụ `sort=name,asc`). Tùy API/truy vấn, `Page` có metadata như `content`, `totalElements`, `totalPages`, `number`, `size`.
- Các API dữ liệu `/categories/**`, `/category-detail/**`, `/drugs/**`, `/merged-ingredient/**`, `/drug-interactions/**` được cấu hình công khai. Các endpoint đăng nhập/đăng ký/xác minh/đăng xuất/introspect và gửi yêu cầu quên mật khẩu cũng được công khai. Endpoint còn lại cần `Authorization: Bearer <JWT>`.
- Mã quyền trong JWT/role: `ADMIN`, `USER`, `MED`. Cấu hình route yêu cầu xác thực nhưng quyền chi tiết có thể phụ thuộc logic service.
- Lỗi được chuyển đổi bởi `GlobalExceptionHandler`; thông tin lỗi cụ thể phụ thuộc `ErrorCode`/exception. Các lỗi HTTP thường gặp: `400` dữ liệu không hợp lệ, `401` thiếu/sai JWT, `404` không tìm thấy, `500` lỗi hệ thống.

## Xác thực và tài khoản

| Method | Endpoint                                           | Auth      | Mô tả / tham số                                                           |
| ------ | -------------------------------------------------- | --------- | ------------------------------------------------------------------------- |
| POST   | `/auth/register`                                   | Công khai | Tạo tài khoản; body `CreateUserRequest`.                                  |
| POST   | `/auth/login`                                      | Công khai | Đăng nhập; body `LoginRequest`.                                           |
| POST   | `/auth/verify-email?email=...&token=...`           | Công khai | Xác minh email bằng mã gửi qua email.                                     |
| POST   | `/auth/verify-forgot-password?email=...&token=...` | Công khai | Xác minh mã quên mật khẩu; trả token xác thực (`AuthenticationResponse`). |
| POST   | `/auth/logout`                                     | Công khai | Body `{"token":"<JWT>"}`; thu hồi token.                                  |
| POST   | `/auth/introspect`                                 | Công khai | Body `{"token":"<JWT>"}`; kiểm tra token, trả `IntrospectResponse`.       |
| POST   | `/users`                                           | Bearer    | Tạo user; body `CreateUserRequest` (thường dùng quản trị).                |
| GET    | `/users`                                           | Bearer    | Danh sách user, phân trang.                                               |
| GET    | `/users/{id}`                                      | Bearer    | Chi tiết user theo ID.                                                    |
| GET    | `/users/username/{username}`                       | Bearer    | Tra cứu theo username.                                                    |
| PUT    | `/users/{id}`                                      | Bearer    | Admin cập nhật user; body `EditUserRequest`.                              |
| DELETE | `/users/{id}`                                      | Bearer    | Xóa user.                                                                 |
| POST   | `/users/forgot-password?email=...`                 | Công khai | Gửi mã đặt lại mật khẩu.                                                  |
| PUT    | `/users/edit`                                      | Bearer    | Cập nhật hồ sơ user hiện tại; body `EditUserRequest`.                     |
| PUT    | `/users/change-password`                           | Bearer    | Body `{"newPassword":"..."}`.                                             |
| PUT    | `/users/update-avatar-img`                         | Bearer    | Form-data field `file` (ảnh); trả URL ảnh.                                |

`CreateUserRequest`: `username` (5–20 ký tự), `password` (6–20), `firstName`, `lastName`, `email`, `role` (`ADMIN|USER|MED`). `EditUserRequest`: `username` (5–20), `firstName` (chỉ chữ cái theo validation hiện tại), `lastName`, `avatarImg`.

## Danh mục, thuốc và tương tác thuốc

### Categories — `/categories` (công khai theo cấu hình)

| Method | Endpoint                      | Tham số/body                                         |
| ------ | ----------------------------- | ---------------------------------------------------- |
| GET    | `/categories`                 | `page`, `size`, `sort`; danh sách phân trang.        |
| GET    | `/categories/{id}`            | ID số nguyên.                                        |
| GET    | `/categories/search?name=...` | `name`, `page`, `size`, `sort`.                      |
| POST   | `/categories`                 | `CategoryRequest`: `{ "name":"...", "slug":"..." }`. |
| PUT    | `/categories/{id}`            | Body `CategoryRequest`.                              |
| DELETE | `/categories/{id}`            | Xóa category.                                        |

### Category details — `/category-detail` (công khai theo cấu hình)

| Method | Endpoint                                    | Tham số/body                                                                  |
| ------ | ------------------------------------------- | ----------------------------------------------------------------------------- |
| GET    | `/category-detail`                          | Phân trang.                                                                   |
| GET    | `/category-detail/{id}`                     | ID số nguyên; trả entity `CategoryDetail`.                                    |
| GET    | `/category-detail/by-category/{categoryId}` | `categoryId` số nguyên và phân trang.                                         |
| GET    | `/category-detail/search?name=...`          | `name` và phân trang.                                                         |
| POST   | `/category-detail`                          | `CategoryDetailRequest`: `{ "name":"...", "content":"...", "categoryId":1 }`. |
| PUT    | `/category-detail/{id}`                     | Body `CategoryDetailRequest`.                                                 |
| DELETE | `/category-detail/{id}`                     | Xóa detail.                                                                   |

### Drugs — `/drugs` (công khai theo cấu hình)

| Method | Endpoint                          | Tham số/body                     |
| ------ | --------------------------------- | -------------------------------- |
| GET    | `/drugs`                          | Danh sách phân trang.            |
| GET    | `/drugs/{id}`                     | ID số nguyên; trả entity `Drug`. |
| GET    | `/drugs/by-category/{categoryId}` | ID category và phân trang.       |
| GET    | `/drugs/search?name=...`          | Tên thuốc và phân trang.         |
| GET    | `/drugs/top10?name=...`           | Gợi ý tối đa 10 thuốc theo tên.  |
| GET    | `/drugs/{id}/ingredients`         | Danh sách tên hoạt chất.         |
| POST   | `/drugs`                          | `DrugRequest` (xem schema dưới). |
| PUT    | `/drugs/{id}`                     | Body `DrugRequest`.              |
| DELETE | `/drugs/{id}`                     | Xóa thuốc.                       |

`DrugRequest`: `name`, `content`, `document`, `slug`, `metadata` (object), `image` (mảng chuỗi), `ingredient` (mảng chuỗi), `info` (object), `categoriesId` (mảng số nguyên).

### Hoạt chất gộp — `/merged-ingredient` (công khai theo cấu hình)

| Method | Endpoint                              | Tham số                                                                                                |
| ------ | ------------------------------------- | ------------------------------------------------------------------------------------------------------ |
| GET    | `/merged-ingredient/suggest?name=...` | Tên hoạt chất cần gợi ý; trả danh sách `MergedIngredientResponse` trực tiếp (không bọc `APIResponse`). |

### Tương tác thuốc — `/drug-interactions` (công khai theo cấu hình)

| Method | Endpoint                                                                       | Tham số/body                                          |
| ------ | ------------------------------------------------------------------------------ | ----------------------------------------------------- |
| GET    | `/drug-interactions`                                                           | Danh sách phân trang.                                 |
| GET    | `/drug-interactions/{id}`                                                      | ID số nguyên.                                         |
| GET    | `/drug-interactions/search-by-ingredients?ingredientNames=A&ingredientNames=B` | Truyền lặp `ingredientNames` cho danh sách hoạt chất. |
| POST   | `/drug-interactions`                                                           | `DrugInteractionRequest`.                             |
| PUT    | `/drug-interactions/{id}`                                                      | Body `DrugInteractionRequest`.                        |
| DELETE | `/drug-interactions/{id}`                                                      | Xóa tương tác.                                        |

`DrugInteractionRequest`: `mucDoNghiemTrong`, `hauQuaCuaTuongTac`, `coCheTuongTac`, `xuTriTuongTac`, `hoatChat1Name`, `hoatChat2Name`, `ingredient1Id`, `ingredient2Id`.

## Đơn thuốc

Tất cả endpoint `/prescriptions` yêu cầu Bearer token theo cấu hình hiện tại.

| Method | Endpoint                                                     | Tham số/body                                                                         |
| ------ | ------------------------------------------------------------ | ------------------------------------------------------------------------------------ |
| POST   | `/prescriptions/scan`                                        | Form-data field `image`; trích xuất nội dung đơn từ ảnh, trả `PrescriptionResponse`. |
| POST   | `/prescriptions`                                             | Tạo đơn, body `CreatePrescriptionRequest`.                                           |
| POST   | `/prescriptions/{id}/copy`                                   | Sao chép đơn.                                                                        |
| GET    | `/prescriptions/search/name?name=...`                        | `name` và tham số phân trang.                                                        |
| GET    | `/prescriptions/search/date?start=YYYY-MM-DD&end=YYYY-MM-DD` | Khoảng ngày và tham số phân trang.                                                   |
| GET    | `/prescriptions/review?listDrugIds=1&listDrugIds=2`          | Danh sách ID thuốc; trả thông tin rà soát tương tác.                                 |
| GET    | `/prescriptions/{id}`                                        | Lấy đơn theo ID.                                                                     |
| PUT    | `/prescriptions/edit/{id}`                                   | Cập nhật trạng thái intake theo ID; không có body.                                   |
| PUT    | `/prescriptions/{id}/accept`                                 | Bệnh nhân chấp nhận đơn; không có body.                                              |
| PUT    | `/prescriptions/{id}/message`                                | Cập nhật message; body là chuỗi JSON, ví dụ `"Ghi chú"`.                             |
| DELETE | `/prescriptions/{id}/doctor`                                 | Bác sĩ xóa đơn.                                                                      |
| DELETE | `/prescriptions/{id}/patient`                                | Bệnh nhân xóa đơn.                                                                   |

`CreatePrescriptionRequest`: `name`, `description`, `userId` (người kê), `patientEmailAddress`, `startDate` (`YYYY-MM-DD`), `message`, `diagnosisNote`, `info` (object), `intakes` (mảng `IntakeRequest`), `image` (chuỗi). `IntakeRequest` gồm `drugName`, `drugId`, `total`, `unit`, `quantitative`, `medicineForm`, `usage`, `timingList`, `noteList`. Enum: `DosageUnit` = `MG|MCG|G|IU|ML|PERCENT`; `MedicineForm` = `TABLET|POWDER|VIAL|SYRUP|TUBE|BOTTLE`; `Usage` = `ORAL|SUBLINGUAL|CHEW|TOPICAL|EYE_DROPS|EAR_DROPS|NASAL_DROPS|IM|IV|SC|RECTAL|VAGINAL`; `Note` = `BEFORE_MEAL|AFTER_MEAL|WITH_MEAL|EMPTY_STOMACH|PRN`. Mỗi phần tử `timingList` theo `MedicationSchedule`.

## Yêu cầu / phản hồi người dùng

Tất cả endpoint `/requests` cần Bearer token.

| Method | Endpoint                  | Tham số/body                                                                      |
| ------ | ------------------------- | --------------------------------------------------------------------------------- | ---- | ----------- |
| POST   | `/requests`               | Tạo yêu cầu; `CreateSuggestionRequest`: `title`, `content`, `typeOfRequest` (`ADD | EDIT | QUESTION`). |
| GET    | `/requests`               | Danh sách phân trang.                                                             |
| GET    | `/requests/{id}`          | Chi tiết yêu cầu.                                                                 |
| GET    | `/requests/type?type=ADD` | Lọc theo loại và phân trang.                                                      |
| GET    | `/requests/user/{userId}` | Lọc theo user và phân trang.                                                      |
| PUT    | `/requests/{id}`          | Cập nhật bằng entity `Request` JSON.                                              |
| DELETE | `/requests/{id}`          | Xóa yêu cầu.                                                                      |

## Mô hình phản hồi và ví dụ

Ví dụ phản hồi bọc:

```json
{
  "code": 1000,
  "message": "Created successfully",
  "result": {}
}
```

Ví dụ đăng nhập:

```http
POST /api/v1/auth/login
Content-Type: application/json
```

```json
{ "email": "user@example.com", "password": "secret" }
```

## OAuth2, WebSocket và OpenAPI

- Google OAuth2 được cấu hình qua Spring Security: bắt đầu tại `/oauth2/authorization/google`; callback `/login/oauth2/code/google`; thành công chuyển tới đường dẫn `/oauth2/success/**` theo cấu hình handler.
- WebSocket endpoint `/ws/**` được cho phép qua lớp HTTP. Cấu hình topic và xác thực handshake nằm tại `WebSocketConfig`/`WebSocketAuthInterceptor`; đây không phải REST API.
- Swagger UI: `http://localhost:8080/swagger-ui/index.html`; OpenAPI JSON: `http://localhost:8080/v3/api-docs`.

## Ghi chú khi tích hợp

- Các API quản lý category/thuốc/tương tác đang được `permitAll()` ở cấp URL; điều này cũng cho phép gọi các thao tác ghi/xóa mà không cần JWT nếu không có bảo vệ khác.
- `Pageable` của Spring Data mặc định `page` bắt đầu từ 0; Postman hiện có một số ví dụ page=1.
- `GET /drug-interactions/search-by-ingredients` nhận danh sách query param lặp, ví dụ `?ingredientNames=Ibuprofen&ingredientNames=Aspirin`.
- `PUT /prescriptions/{id}/message` nhận chuỗi JSON, không phải object JSON `{ "message": ... }`.
- Các kiểu trả về nguyên entity có thể lộ rộng trường theo cấu trúc entity; schema JSON chi tiết được phản ánh bởi phiên bản code đang chạy.
