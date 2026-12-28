# 家庭助手 · 服务端 API 契约（v1 草案）

分支：`feature/family-assistant-backend`。依据：设计稿 `design/family-assistant/`、《家庭助手设计稿评审》、《家庭周菜单 · 关键业务场景》。

所有接口沿用现有返回壳：

```json
{ "code": "OK", "message": "success", "data": { ... } }
```

失败时 HTTP 仍是 200，`code` 是对外错误码（见文末），`data` 为 null。时间一律 Asia/Shanghai，日期 `yyyy-MM-dd`，时间 ISO-8601 本地时间（`2026-12-06T15:00:00`）。

## 0. 身份与凭证

| 调用方 | 凭证 | 说明 |
|---|---|---|
| 登录用户（手机） | `Authorization: Bearer <access token>` | 现有登录流程不变 |
| 绑定的 iPad | `Authorization: Bearer <device token>` | 见第 7 节；只能看菜单、点喜欢、加菜 |
| 游客 | 不带凭证 | 只能用 `/api/v1/public/**` |

iPad 做“喜欢 / 加菜”时必须带 `X-Acting-Member: <memberId>`（“我是谁”选的人），服务端校验此人属于该家庭且是已加入或不用 App 的成员。

### ID 规则

- `familyId`：`F` + 32 位随机十六进制，**不再是户主 user_id**。老家庭在升级时自动迁移成新 ID，菜单数据一起迁移。
- `memberId`：`FM` + 32 位随机十六进制。一个人在每个家庭里有一个 memberId；不用 App 的家人也有 memberId。
- 邀请码、绑定码都是单独的随机码，不含家庭 ID 或手机号。

### “当前家庭”

需要家庭的菜单接口都默认用**我的默认家庭**；可加查询参数 `familyId=` 指定我所在的其他家庭。第一次调用任何家庭/菜单接口时，如果我还不属于任何家庭，服务端自动建一个“<昵称>的家”（无昵称时叫“我的家”），我是户主，并设为默认家庭。

---

## 1. 家庭

### 1.1 我的家庭列表 `GET /api/v1/families`

```json
[{
  "familyId": "F3a9…", "name": "Mike的家",
  "myRole": "HEAD",            // HEAD | MEMBER
  "myMemberId": "FM…",
  "isDefault": true,
  "headName": "Mike",
  "memberCount": 3,            // 已加入 + 不用 App 的家人
  "pendingCount": 1            // 待加入（邀请未确认）
}]
```

### 1.2 家庭详情 `GET /api/v1/families/{familyId}`（`familyId` 可写 `current` 表示默认家庭）

```json
{
  "familyId": "F…", "name": "Mike的家", "myRole": "HEAD", "myMemberId": "FM…", "isDefault": true,
  "members": [ FamilyMember, ... ]
}
```

`FamilyMember`：

```json
{
  "memberId": "FM…",
  "displayName": "奶奶",        // 全家统一的称呼
  "relation": "PARENT",        // 可空；SPOUSE | CHILD | PARENT | SIBLING | GRANDPARENT | OTHER
  "ageBand": "SENIOR",         // 可空；CHILD(<14) | TEEN | ADULT | SENIOR
  "role": "MEMBER",            // HEAD | MEMBER
  "status": "ACTIVE",          // ACTIVE | PENDING（已发邀请、未确认）
  "hasApp": false,             // 是否关联了 App 账号
  "isMe": false,
  "phoneMasked": "139****5678" // 可空；只给户主和本人看
}
```

成员数显示建议：`ACTIVE` 计入人数，`PENDING` 单独写“1 位待加入”。

### 1.3 新建家庭 `POST /api/v1/families`　`{ "name": "爸妈家" }` → 家庭详情。我是户主。不自动设为默认。

### 1.4 设默认家庭 `PUT /api/v1/families/default`　`{ "familyId": "F…" }` → 家庭列表。

### 1.5 改家庭名 `PATCH /api/v1/families/{familyId}`　`{ "name": "…" }`（1–20 字）→ 家庭详情。仅户主。

### 1.6 转让户主 `POST /api/v1/families/{familyId}/transfer-head`　`{ "memberId": "FM…" }`。仅户主；对方必须是 `ACTIVE` 且 `hasApp=true`。转让后我变成 MEMBER。iPad 绑定不受影响。

### 1.7 退出家庭 `POST /api/v1/families/{familyId}/leave`。户主不能退出（先转让）。退出后：我加的菜保留并仍显示我的名字；我不再计入以后的人数；若这是我的默认家庭，默认切回我自己当户主的家庭（没有就新建）。

### 1.8 成员

| 方法 | 路径 | 谁能调 | 说明 |
|---|---|---|---|
| POST | `/api/v1/families/{familyId}/members` | 户主 | 加“不用 App 的家人”：`{displayName, relation?, ageBand?, phone?, guardianConsent?}`。`ageBand=CHILD` 时 `guardianConsent` 必须为 true。返回 FamilyMember（`status=ACTIVE, hasApp=false`） |
| PATCH | `/api/v1/families/{familyId}/members/{memberId}` | 户主改任何人；本人改自己 | `{displayName?, relation?, ageBand?, phone?}` |
| DELETE | `/api/v1/families/{familyId}/members/{memberId}` | 户主 | 不能移除户主。被移除的人同 1.7 |

`phone` 只做展示和以后的核对，校验 `^1\d{10}$`，提交前请去掉空格。

---

## 2. 邀请（微信确认）

1. 户主创建邀请，拿到链接，用系统分享发到微信。
2. 对方在微信里打开链接 → 跳 App（Universal Link），未装 App 则落地页提示下载。
3. App 用 `GET /api/v1/public/invites/{code}` 展示“谁邀请你加入哪个家”，对方点“确认加入”调 `accept`。

规则（Mike 12/4 已定）：确认时**暂不核对**被邀请的手机号；链接 **24 小时有效、只能用一次**；户主可撤回。

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| POST | `/api/v1/families/{familyId}/invites` | 户主 | `{displayName, relation?, ageBand?, phone?}` 新建待加入成员并发邀请；或 `{memberId}` 给已有的“不用 App 的家人”发邀请（接受后把账号关联到这个成员）。返回 `Invite` |
| GET | `/api/v1/families/{familyId}/invites` | 户主 | 未过期的待确认邀请列表 |
| DELETE | `/api/v1/families/{familyId}/invites/{code}` | 户主 | 撤回；新建的待加入成员一并删除 |
| GET | `/api/v1/public/invites/{code}` | 无 | 邀请预览 |
| POST | `/api/v1/invites/{code}/accept` | 登录 | `{ "setDefault": true }` → 家庭详情 |
| POST | `/api/v1/invites/{code}/decline` | 登录 | 拒绝；待加入成员删除 |
| GET | `/api/v1/invites/mine` | 登录 | 邀请里填的手机号等于我登录手机号的待确认邀请（用于“切换家庭”页显示“接受/拒绝”） |

`Invite`：

```json
{
  "code": "k7Qm…",                       // 32 位随机码
  "inviteUrl": "https://<invite-base-url>/k7Qm…",
  "familyId": "F…", "familyName": "Mike的家",
  "memberId": "FM…", "displayName": "奶奶",
  "inviterName": "Mike",
  "phoneMasked": "139****5678",          // 可空
  "status": "PENDING",                    // PENDING | ACCEPTED | DECLINED | REVOKED | EXPIRED
  "expiresAt": "2026-12-05T16:20:00"
}
```

公开预览只返回 `familyName, inviterName, displayName, status, expiresAt`。

已经是该家庭成员的人再接受，返回 `FAMILY_ALREADY_MEMBER`。

---

## 3. 我的忌口和过敏（个人资料）

`GET /api/v1/me/diet` / `PUT /api/v1/me/diet`

```json
{ "avoid": ["香菜", "羊肉"], "allergies": ["花生"], "consented": true }
```

- 每项 1–10 字，最多 20 项。只存“不吃什么、对什么过敏”，不存病名。
- 第一次保存非空内容时必须带 `"consent": true`（健康信息单独同意），否则 `DIET_CONSENT_REQUIRED`。
- 不用 App 的家人由户主改：`GET/PUT /api/v1/families/{familyId}/members/{memberId}/diet`（同样的结构；对有 App 的成员户主只读）。
- 生成菜单和换一道时，当餐在家吃的人的忌口和过敏会作为硬条件发给模型（不带身份）。不会显示在 iPad 上。

---

## 4. 菜单设置

### 4.1 饮食偏好 `GET/PUT /api/v1/families/{familyId}/menu-preferences`

```json
{
  "city": "上海",
  "cuisines": ["本帮菜", "粤菜"],
  "suggestedCity": "北京",   // 只读：户主最近定位的城市和菜单城市不同时给出，App 问户主要不要改；不会自动切换
  "canEdit": true            // 户主 true
}
```

PUT 只收 `{city, cuisines}`，仅户主。`city` 2–10 个汉字，自动去掉“市”；`cuisines` 最多 5 个，每个 2–6 个汉字。新城市从下一次生成起生效。

城市列表（游客和选择器用）：`GET /api/v1/public/menu/cities` → `["北京","上海",…]`。

### 4.2 谁在家吃饭（每人时间表）

`GET /api/v1/families/{familyId}/meal-schedule`

```json
{ "members": [{
  "memberId": "FM…", "displayName": "爸爸", "canEdit": true,
  "weekday": { "breakfast": true, "lunch": false, "dinner": true },
  "weekend": { "breakfast": true, "lunch": true,  "dinner": true }
}]}
```

默认三餐都在家。`PUT /api/v1/families/{familyId}/meal-schedule/{memberId}`　body 为 `{weekday, weekend}`。本人或户主可改。改动立即用于人数显示和以后的生成；已经生成的菜不会自动增减（见 4.4）。

### 4.3 临时变化

`GET /api/v1/families/{familyId}/meal-changes?from=2026-12-07&to=2026-12-13`
`POST /api/v1/families/{familyId}/meal-changes`

```json
{
  "type": "AWAY",                 // AWAY 有人不在家 | HOME 有人额外在家 | GUESTS 来客人
  "memberId": "FM…",              // AWAY/HOME 必填
  "guestCount": 2,                // GUESTS 必填，1–30
  "startDate": "2026-12-08", "endDate": "2026-12-09",   // 最长 31 天
  "meals": ["BREAKFAST", "LUNCH", "DINNER"],
  "note": "出差"                  // 可空，最多 50 字；只在手机上显示
}
```

返回：

```json
{
  "change": { "changeId": "MC…", "type": "AWAY", "memberId": "FM…", "memberName": "爸爸", "guestCount": null,
              "startDate": "…", "endDate": "…", "meals": [...], "note": "出差",
              "createdByMemberId": "FM…", "createdByName": "妈妈", "canDelete": true },
  "affectedMeals": [ { "date": "2026-12-08", "mealType": "DINNER",
                       "headcount": 3, "targetDishCount": 3, "currentDishCount": 4 } ]
}
```

- 已经过去的餐不能登记（餐的截止时间：早餐 10:00、午餐 14:00、晚餐 20:00）。今天还没过的餐可以登记。
- `DELETE /api/v1/families/{familyId}/meal-changes/{changeId}`：登记人或户主。

### 4.4 一餐几道菜

- 人数 = 时间表里这餐在家的成员（已加入 + 不用 App 的家人）− 不在家 + 额外在家 + 客人。
- 午餐/晚餐道数 = 人数，汤算一道，**最少 2 道，没有上限**；早餐固定 2 样。人数为 0：这餐不在家吃，不生成菜。
- 生成时，先加的手动菜计入道数，自动菜只补差额。
- 生成后人数变化**不自动改菜**。App 用 `affectedMeals` 或菜单里的 `headcount/targetDishCount` 提示，用户点“按人数补菜”才调用 5.6。

---

## 5. 周菜单

### 5.1 查询 `GET /api/v1/menu/weekly?weekOf=2026-12-07[&familyId=F…]`

登录用户和 iPad 都能调。`weekOf` 为周内任意一天，省略 = 本周。

```json
{
  "familyId": "F…", "familyName": "Mike的家",
  "weekOf": "2026-12-07",
  "city": "上海", "cuisines": ["本帮菜"],
  "status": "GENERATED",                 // GENERATED | NOT_GENERATED（待生成）| FAILED（生成失败，可重试）
  "generated": true,                     // 兼容旧版 App，= status==GENERATED
  "scheduledGenerateAt": "2026-12-06T15:00:00",   // 这周的自动生成时间（上周日 15:00）
  "canGenerateNow": false,               // 本周或下周、且还没生成时为 true
  "seasonTip": "…",
  "days": [{
    "date": "2026-12-07", "dayLabel": "周一",
    "breakfast": "…；…", "lunch": "…", "dinner": "…",   // 兼容旧版
    "keyVegetables": ["冬笋", "菠菜"],
    "items": [ MenuItem, ... ],                           // 兼容旧版：当天全部菜
    "meals": [{
      "mealType": "LUNCH",
      "headcount": 2, "targetDishCount": 2,
      "isPast": false,                 // 过了截止时间：早餐 10:00、午餐 14:00、晚餐 20:00
      "items": [ MenuItem, ... ],
      "adjustment": { "adjustmentId": "MA…", "headcount": 6, "addedItemIds": ["MI…"] }   // 最近一次可撤销的“按人数补菜”，没有为 null
    }, ...]                                               // 固定 3 个：BREAKFAST, LUNCH, DINNER
  }, ...]                                                 // 固定 7 天
}
```

`MenuItem`：

```json
{
  "itemId": "MI…", "date": "2026-12-07", "mealType": "LUNCH",
  "dishName": "清蒸鲈鱼",
  "category": "MEAT",          // MEAT 荤 | VEG 素 | SOUP 汤 | STAPLE 主食 | OTHER；手动加的为 null
  "cookMinutes": 25,           // 可空
  "reason": "本地时令",          // 可空，推荐理由
  "source": "AUTO",            // AUTO | MANUAL
  "createdBy": "U139…",        // 兼容旧版：添加人 userId，AUTO 为 null；iPad 代加时为 null
  "addedBy": { "memberId": "FM…", "displayName": "妈妈" },   // AUTO 为 null
  "createdAt": "2026-12-04T09:30:00",
  "likeCount": 2,
  "likedByMe": true,           // iPad：按 X-Acting-Member 计算；没带则 false
  "likedBy": [{ "memberId": "FM…", "displayName": "爸爸" }],
  "canSwap": true,             // 只有 AUTO 菜能换一道
  "canDelete": true,           // 登录成员都能删；iPad 为 false
  "previousDishName": null     // 换过一道时为原菜名，可用于撤销
}
```

- 状态说明：周日 15:00 前，下周是 `NOT_GENERATED`（待生成），只有家人手动加的菜。本周没生成时，第一次打开会按需生成。
- iPad 的返回里不含谁不在家、去了哪；只有每餐人数。

### 5.2 立即生成 `POST /api/v1/menu/weekly/generate`　`{ "weekOf": "2026-12-07" }`

登录成员都能调（iPad 不能）。只允许本周和下周；已经生成的直接返回现有菜单（幂等，不再调模型）。同一家庭同一周 1 分钟内只会真正调用一次模型，其余返回 `MENU_GENERATING`。失败返回 `MENU_GENERATE_FAILED`，周菜单 `status=FAILED`。周日的定时任务会跳过已生成的家庭，并在 15:00–23:00 每小时重试失败或遗漏的家庭。定时任务只给“至少有一位成员把它设为默认家庭”的家庭生成（例如加入别人家后，自己那个没人用的家不再花模型调用）；没生成的家庭切过去后本周会按需生成，下周可点“立即生成”。本周按需生成失败后，10 分钟内打开不会重试，避免反复调用模型。

### 5.3 加菜 `POST /api/v1/menu/items`

```json
{ "date": "2026-12-08", "mealType": "DINNER", "dishName": "腌笃鲜", "familyId": "F…" }
```

`familyId` 可空（默认家庭）。允许过去的日期。返回 MenuItem，另加 `"similarInWeek": ["冬笋腌笃鲜"]`（本周已有相似菜时提示，不拦）。iPad 需带 `X-Acting-Member`。

### 5.4 删菜 `DELETE /api/v1/menu/items/{itemId}`

家里任何登录成员都能删任何菜，**自动推荐的菜也能删**。iPad 不能删（`DEVICE_ACTION_NOT_ALLOWED`）。

返回 `{ "undoToken": "<itemId>", "undoExpiresAt": "2026-12-04T16:40:00" }`。10 分钟内可撤销：`POST /api/v1/menu/items/{itemId}/restore` → MenuItem；超时返回 `MENU_UNDO_EXPIRED`。

### 5.4.1 菜品详情 `GET /api/v1/menu/items/{itemId}/detail`

```json
{ "item": MenuItem, "servings": 4,
  "ingredients": [ { "name": "鲈鱼", "quantity": "600克" }, { "name": "盐", "quantity": "适量" } ],
  "steps": [ "…", "…" ] }
```

`servings` = 这餐人数（至少 1），用量按人数放大。第一次打开时调用模型，之后按菜名缓存（各家庭共用）。iPad 也能调。

### 5.5 换一道 `POST /api/v1/menu/items/{itemId}/swap`

只能换 `AUTO` 菜；手动加的菜返回 `MENU_SWAP_NOT_ALLOWED`。同类别、避开本周和上周已有的菜、避开当餐在家的人的忌口过敏。原地替换菜名（itemId 不变，喜欢清零），返回新的 MenuItem（`previousDishName` 为原菜名）。每个家庭每天最多 30 次（`MENU_SWAP_LIMIT`）。撤销：`POST /api/v1/menu/items/{itemId}/swap/undo` 恢复原菜名。iPad 不能换。

### 5.6 按人数补菜 `POST /api/v1/menu/meals/adjust`

```json
{ "date": "2026-12-12", "mealType": "DINNER", "familyId": "F…" }
```

把这餐补到 `targetDishCount`（只加 AUTO 菜，不删菜）。返回 `{ "adjustmentId": "MA…", "headcount": 6, "addedItems": [MenuItem…] }`；已够数时 `addedItems` 为空、`adjustmentId` 为 null。撤销：`DELETE /api/v1/menu/adjustments/{adjustmentId}`，删除这次补的、还在菜单上的菜。已过去的餐不能补。

### 5.7 喜欢

- `PUT /api/v1/menu/items/{itemId}/like` → MenuItem（每人一次，重复调用无副作用）
- `DELETE /api/v1/menu/items/{itemId}/like` → MenuItem（取消）
- iPad 需带 `X-Acting-Member`。旧接口 `POST /api/v1/menu/preference` 保留（只记长期口味）。

---

## 6. 游客（不登录）

`GET /api/v1/public/menu/weekly?city=上海&weekOf=2026-12-07`

- `city` 必须在 `GET /api/v1/public/menu/cities` 列表里，否则 `MENU_CITY_NOT_SUPPORTED`。
- 按城市 + 周缓存，全国共用一份；本周第一次访问时生成，下周在周日 15:00 后才有。
- 返回结构同 5.1，但 `familyId=null`，每道菜 `likeCount=0, likedByMe=false, likedBy=[], canSwap=false, canDelete=false`，`headcount` 为 3（按三口之家）。
- 同一 IP 每分钟最多 30 次（`RATE_LIMITED`）。

---

## 7. iPad 共享设备

**绑定流程**：iPad（未登录）申请绑定码并显示二维码 → 户主手机扫码确认 → iPad 轮询拿到设备凭证。

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| POST | `/api/v1/public/devices/pairing` | 无 | `{deviceName: "厨房 iPad"}` → `{pairingCode, pollSecret, qrPayload, expiresAt}`，5 分钟有效。`pairingCode` 是 6 位数字，户主可以扫码也可以手输 |
| GET | `/api/v1/public/devices/pairing/{pairingCode}?pollSecret=…` | 无 | `{status: WAITING|BOUND|EXPIRED, deviceToken?, familyId?, familyName?}`；`deviceToken` 只返回一次 |
| POST | `/api/v1/families/{familyId}/devices` | 户主 | `{pairingCode}` 绑定 → Device。每个户主 10 分钟内最多试 10 次 |
| GET | `/api/v1/families/{familyId}/devices` | 家庭成员 | 设备列表 |
| DELETE | `/api/v1/families/{familyId}/devices/{deviceId}` | 户主 | 解绑，设备凭证立即失效 |
| GET | `/api/v1/device/me` | 设备凭证 | `{deviceId, deviceName, familyId, familyName, members:[{memberId, displayName, ageBand}]}`（“我是谁”头像用，不含手机号） |

`qrPayload` = `easyfamily://bind-device?code=<pairingCode>`。`Device`：`{deviceId, deviceName, boundAt, boundByName, lastSeenAt}`。

设备凭证：不过期，直到解绑；换户主后仍然有效。设备凭证能调：`GET /api/v1/menu/weekly`、`POST /api/v1/menu/items`、`PUT/DELETE /api/v1/menu/items/{id}/like`、`GET /api/v1/device/me`，以及 7.1 的接口。其他接口一律 `UNAUTHORIZED`。

### 7.1 家庭数据（账单、资产、车辆）

默认关闭。户主为某台 iPad 设置 6 位数字密码后，iPad 输入密码可以**只读**查看户主在手机上能看到的内容：户主自己的账单、资产、负债、车辆，以及每位家人的收支合计（不含家人的账单明细）。

| 方法 | 路径 | 鉴权 | 说明 |
|---|---|---|---|
| PUT | `/api/v1/families/{familyId}/devices/{deviceId}/pin` | 户主 | `{pin: "6 位数字"}`，打开或更换密码；已解锁的会话立即失效 |
| DELETE | `/api/v1/families/{familyId}/devices/{deviceId}/pin` | 户主 | 关闭 |
| POST | `/api/v1/device/unlock` | 设备凭证 | `{pin}` → `{unlockToken, expiresAt}`，15 分钟有效。连续输错 5 次锁 15 分钟 |
| POST | `/api/v1/device/lock` | 设备凭证 | 立即锁定 |
| GET | `/api/v1/device/finance?month=2026-12` | 设备凭证 + `X-Device-Unlock` | `{month, report, familyStats}`，结构同 `/finance/health-report` 和 `/bill/family-stats` |
| GET | `/api/v1/device/bills?month=2026-12` | 同上 | 结构同 `GET /bill` |
| GET | `/api/v1/device/vehicles`、`/api/v1/device/vehicles/{id}/records` | 同上 | 结构同手机端接口 |

- `Device` 和 `/device/me` 增加 `dataEnabled`。
- 换户主后，原户主设的密码失效，新户主要重新设置；不会自动显示新户主的数据。
- `X-Device-Unlock` 和密码不写入接口日志。
- 错误码：`DEVICE_DATA_DISABLED` 未打开、`DEVICE_DATA_LOCKED` 需要输入密码、`DEVICE_PIN_WRONG` 密码不对、`DEVICE_PIN_LOCKED` 输错次数太多。

### 7.2 谁能看家庭财务（手机）

- **自己的**资产、负债、财务健康始终可读写，与家庭角色无关：加入、切换家庭或被别人授权都不影响。
- **别人分享的**：对方在“财务授权”里填了我的手机号后，`GET /asset`、`GET /liability`、`GET /finance/health-report` 加 `?view=family` 可**只读**查看对方的数据；没有授权返回 `FINANCE_ACCESS_DENIED`。不带 `view` 一律返回自己的。
- `GET /finance/my-role` → `{role, headUserId, headName}`。`role`：`head` 默认家庭的户主（独自一人也是）；`viewer` 不是户主，但有人分享给我；`none` 其他。`headUserId`/`headName` 是分享人，**户主也可能有**；多人分享时优先取默认家庭的户主，否则取最早授权的。
- 授权管理和 `GET /bill/family-stats` 仍只限户主。全家收支里，旧版按手机号加入、还没打开过新版的成员也计入；普通“不用 App 的家人”即使填了手机号也不计入。

---

## 8. 旧接口

- `GET/POST/PUT/DELETE /api/v1/family/members`：保留给旧版 App，改为读写**默认家庭**的成员（不含自己）。新增成员按“不用 App 的家人”处理，**不会再按手机号自动入家**；要加入需走邀请。
- `GET /api/v1/menu/weekly`、`POST /api/v1/menu/items`、`DELETE /api/v1/menu/items/{id}`、`POST /api/v1/menu/preference`：字段只增不减，旧字段保留。

---

## 9. 错误码

`code` 是对外错误码，括号里是服务端内部码（日志里看得到）。

| 对外 code | 内部码 | 场景 |
|---|---|---|
| UNAUTHORIZED | UNAUTHORIZED | 未登录；设备凭证调了不允许的接口 |
| FAMILY_NOT_FOUND | FAMILY_NOT_FOUND | 家庭不存在或我不在其中 |
| FAMILY_FORBIDDEN | FAMILY_HEAD_REQUIRED | 需要户主 |
| FAMILY_FORBIDDEN | FAMILY_EDIT_FORBIDDEN | 改不了别人的信息/时间表 |
| BIZ_ERROR | FAMILY_MEMBER_NOT_FOUND | 成员不存在 |
| FAMILY_INVALID | FAMILY_HEAD_CANNOT_LEAVE | 户主要先转让 |
| FAMILY_INVALID | FAMILY_CANNOT_REMOVE_HEAD | 不能移除户主 |
| FAMILY_INVALID | FAMILY_TRANSFER_INVALID | 转让对象不是已加入的 App 用户 |
| FAMILY_INVALID | FAMILY_CHILD_CONSENT_REQUIRED | 添加孩子未勾选监护人同意 |
| INVALID_PARAM | FAMILY_INVALID_NAME / FAMILY_INVALID_PHONE | 名称、手机号格式 |
| INVITE_INVALID | INVITE_NOT_FOUND / INVITE_EXPIRED / INVITE_USED | 邀请不存在、过期、已用或已撤回 |
| FAMILY_ALREADY_MEMBER | FAMILY_ALREADY_MEMBER | 已经在这个家庭 |
| INVALID_PARAM | DIET_INVALID | 忌口/过敏格式 |
| DIET_CONSENT_REQUIRED | DIET_CONSENT_REQUIRED | 首次保存未同意 |
| INVALID_PARAM | MENU_INVALID_DATE / MENU_INVALID_MEAL_TYPE / MENU_INVALID_DISH_NAME / MENU_INVALID_CITY / MEAL_CHANGE_INVALID | 参数 |
| MEAL_PAST | MEAL_PAST | 这餐已经过去 |
| BIZ_ERROR | MENU_ITEM_NOT_FOUND / MEAL_CHANGE_NOT_FOUND / MENU_ADJUSTMENT_NOT_FOUND | 不存在或无权 |
| MENU_SWAP_NOT_ALLOWED | MENU_SWAP_NOT_ALLOWED | 家人加的菜不能换 |
| RATE_LIMITED | MENU_SWAP_LIMIT / RATE_LIMITED | 次数超限 |
| MENU_UNDO_EXPIRED | MENU_UNDO_EXPIRED | 删除超过 10 分钟，不能撤销 |
| MENU_GENERATING | MENU_GENERATING | 正在生成，稍后刷新 |
| MENU_GENERATE_FAILED | MENU_GENERATE_FAILED | 生成失败，可重试 |
| INVALID_PARAM | MENU_WEEK_NOT_ALLOWED | 只能生成本周或下周 |
| MENU_CITY_NOT_SUPPORTED | MENU_CITY_NOT_SUPPORTED | 游客城市不在列表 |
| DEVICE_ACTION_NOT_ALLOWED | DEVICE_ACTION_NOT_ALLOWED | iPad 不能做的操作 |
| DEVICE_MEMBER_REQUIRED | DEVICE_MEMBER_REQUIRED | iPad 没带或带错 `X-Acting-Member` |
| DEVICE_PAIRING_INVALID | DEVICE_PAIRING_INVALID | 绑定码无效或过期 |

---

## 10. 测试钩子

- **模型**：测试里 `@MockBean LlmProvider`。生成整周时，模型返回：

```json
{ "weekOf": "2026-12-07", "city": "上海", "seasonTip": "…",
  "days": [ { "date": "2026-12-07", "dayLabel": "周一",
              "breakfast": [ {"name": "小米粥", "category": "STAPLE", "cookMinutes": 20, "reason": "暖胃"} ],
              "lunch": [ … ], "dinner": [ … ],
              "keyVegetables": ["冬笋"] } ] }
```

  每餐也可以是旧格式的字符串（`"breakfast": "豆浆；包子"`，按“；”拆成多道）。服务端会按目标道数截断，多出的丢弃。
  换一道和按人数补菜调用同一个 `LlmProvider.chat`，返回 `{ "dishes": [ {"name": "…", "category": "VEG"} ] }`。菜品详情返回 `{ "ingredients": [ {"name": "鲈鱼", "amount": 150, "unit": "克"} ], "steps": ["…"] }`（一人份）。提示词第一行是 `[TASK:WEEK]`、`[TASK:SWAP]`、`[TASK:TOPUP]` 或 `[TASK:DETAIL]`，测试可以按它分流；整周提示词里带这周周一的日期（yyyy-MM-dd）。
- **时钟**：沿用 `menuClock` Bean（`WeeklyMenuQueryTest.MutableClock`），餐截止时间、待生成、邀请过期、绑定码过期都按它算。
- **微信确认**：没有微信回调；测试直接调 `POST /api/v1/invites/{code}/accept`。
- **iPad**：`POST /api/v1/public/devices/pairing` → 户主 `POST /families/{id}/devices` → 轮询拿 `deviceToken`。
