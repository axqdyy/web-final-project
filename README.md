# 多站点广告精准投放生态圈

这是一个由 **5 个独立 Spring Boot 应用**组成的广告生态演示项目：

| 站点 | 端口 | 独立数据库 | 说明 |
|---|---:|---|---|
| 星河优选（电商） | 8081 | `data/ecommerce/ecommerce.db` | 商品、商家、浏览行为、广告素材与预算 |
| 灯塔广告平台 | 8082 | `data/platform/platform.db` | 会员、审核、兴趣、投放、计费和结算 |
| 今日透镜（新闻） | 8083 | `data/news/news.db` | 新闻内容与原生信息流广告 |
| 微风广场（图文） | 8084 | `data/feed/feed.db` | 仿微博图文动态与广告卡片 |
| 片刻映像（视频） | 8085 | `data/video/video.db` | 仿抖音沉浸式短视频与视频广告浮层 |

## 核心设计

- 五个应用拥有独立的启动类和 SQLite 数据源。
- 各站点之间只通过 HTTP JSON API 交换数据，不共享 Repository、Entity 或数据库连接。
- 电商站通过伙伴密钥向广告平台实时上报商品浏览事件。
- 广告平台按“品类 + 标签”计算兴趣分，并按时间衰减。
- 广告平台统一保存虚拟手机号账号，电商与媒体通过平台 API 识别同一个 `userUid`。
- 电商站登录后上报商品兴趣；媒体站按虚拟手机号解析 UID，再用该 UID 请求广告。
- 广告只从“已审核、运行中、预算和排期有效”的活动中匹配。
- 匹配优先考虑近期兴趣相关度，同等相关度下比较出价。
- 曝光和点击事件由媒体站回传，平台使用唯一事件编号做幂等结算。
- 支持 CPM 与 CPC 两种计费方式，预算耗尽后自动暂停。

## 技术栈

- Java 21
- Spring Boot 3.5.16
- Spring MVC、Thymeleaf、Spring JDBC
- SQLite + `sqlite-jdbc`
- Maven Wrapper 未内置；IntelliJ IDEA 自带的 Maven 可直接使用
- 原生 HTML/CSS/JavaScript，无在线 CDN 依赖

## 在 IDEA 中运行

1. 用 IDEA 打开根目录的 [pom.xml](./pom.xml)，选择 **Open as Project**。
2. 将 Project SDK 设置为 JDK 21。本机已有：
   `C:\Users\Y\.jdks\temurin-21.0.11`
3. 等待 Maven 导入完成。
4. 首次构建可执行根目录 Maven 的 `package`。
5. 依次启动以下 Main Class：

```text
com.adx.ecommerce.EcommerceApplication
com.adx.platform.PlatformApplication
com.adx.news.NewsApplication
com.adx.feed.FeedApplication
com.adx.video.VideoApplication
```

项目也为这五个应用提供了 IDEA Run Configuration，位于 `.run/`。如果希望一次启动全部服务，可以运行项目根目录中的 `start-all.ps1`。

首次启动时，五个应用会分别在 `data/` 下创建自己的数据库和演示数据。

## 演示账号

所有演示密码均为 `demo123`。

| 站点 | 账号 | 角色 |
|---|---|---|
| 电商站 / 平台账号 | `13800000001` | 消费者“星辰” |
| 电商站 / 平台账号 | `13800000002` | 消费者“柔光” |
| 电商站 | `merchant` | 星河数码商家，入口 `/merchant/login` |
| 电商站 | `beauty` | 柔光美妆商家 |
| 广告平台 | `admin` | 系统管理员 |
| 广告平台 | `advertiser` | 星河数码广告投放商 |
| 广告平台 | `beautyad` | 柔光美妆广告投放商 |
| 广告平台 | `publisher` | 今日透镜广告位提供者 |
| 广告平台 | `feedpub` | 微风广场广告位提供者 |
| 广告平台 | `videopub` | 片刻映像广告位提供者 |

## 精准投放演示

1. 在电商站使用虚拟手机号 `13800000001`、密码 `demo123` 登录。
2. 进入“星光 X1 Pro”详情页，页面会显示兴趣事件已经同步。
3. 打开新闻站 <http://localhost:8083>，在账号入口输入同一个虚拟手机号 `13800000001`。
4. 平台按虚拟手机号查出同一个 `userUid`，新闻信息流出现手机相关广告。
5. 使用 `13800000002` 登录电商站并浏览“云柔修护面霜”，再到图文或视频站输入该手机号，广告会变成美妆内容。
6. 点击广告会先由媒体上报点击，再由平台跳回电商商品页。

账号主键是平台生成的 `userUid`，虚拟手机号只用于注册、登录和查询账号。媒体站 Session 保存的是 UID，不再使用匿名访客 Cookie。

## 广告申请与审核演示

1. 使用 `merchant` 登录电商站，在商家中心选择商品、填写素材和预算并提交。
2. 使用 `admin` 登录广告平台，在“广告审核”中通过或驳回。
3. 使用 `advertiser` 登录广告平台，在投放工作台启动活动。
4. 浏览对应品类商品后访问任一媒体站，新广告会参与兴趣匹配。
5. 广告主后台可查看曝光、点击、点击率、消耗和预算进度。
6. 广告位提供者后台可启停媒体广告位、设置参考 CPM 并查看收入和结算流水。

## 主要伙伴 API

所有伙伴 API 都要求请求头：

```text
X-Partner-Key: eco-platform-demo-key-2026
```

| 方法 | 路径 | 调用方 | 用途 |
|---|---|---|---|
| POST | `/api/identity/register` | 电商站 | 用虚拟手机号注册普通用户 |
| POST | `/api/identity/login` | 电商站 | 验证虚拟手机号账号 |
| POST | `/api/identity/resolve` | 媒体站 | 按虚拟手机号查询账号 UID |
| POST | `/api/tracking/product-view` | 电商站 | 使用 UID 上报商品浏览与兴趣 |
| POST | `/api/partner/ads` | 电商站 | 提交广告素材和预算 |
| GET | `/api/partner/ads/{id}/status` | 电商站 | 同步广告审核状态 |
| POST | `/api/ads/request` | 媒体站 | 请求精准匹配广告 |
| POST | `/api/ads/events` | 媒体站 | 上报曝光或点击 |
| GET | `/api/ads/landing` | 媒体站 | 获取点击后的落地页 |

## 数据库边界

每个媒体站只保存自己的内容与广告事件回执。平台保存会员状态、兴趣档案、广告、活动、投放凭证和计费流水。跨站数据使用以下外部标识建立逻辑关联：

```text
merchantRef  = EM-001
mediaRef     = MEDIA-NEWS / MEDIA-FEED / MEDIA-VIDEO
productRef   = ECP-1
userUid      = 广告平台生成的内部账号编号
```

这些标识不是跨数据库外键。平台无法直接查询任何站点后台表。

## 已验证链路

- 五个模块 Maven 编译和打包通过。
- 五个站点健康检查通过。
- 新闻、图文、视频三个媒体站都能解析虚拟手机号账号并渲染广告。
- 同一个虚拟手机号在电商和媒体站解析为同一个 UID；不同账号保持不同兴趣。
- 未登录商品页会跳转到用户登录，未识别账号的媒体页不会请求精准广告。
- 商家提交、管理员审核、投放商启动、媒体返回新广告的完整闭环通过。
- 曝光成功结算 2 分，活动消耗和媒体收入同步更新。
- 点击返回 302，并跳转到对应电商商品详情页。
- 管理员页面、广告主页面、广告位提供者页面和商家页面可正常访问。
