# Kubus iOS 代码审计报告

审计日期：2026-12-22
审计对象：`iosApp/`（21 个 Swift 文件）+ `shared/src/iosMain/`（7 个 Kotlin 文件）+ `iosApp/project.yml`、`Info.plist`、`.circleci/config.yml`、`.github/workflows/ios-ci.yml`、两份 `Localizable.strings`
版本：iOS 2.5.0 (build 61)，Swift 6.0，deploymentTarget iOS 26.1

结论：**5 个高危、17 个中危、12 个低危**。代码风格干净（全仓 `iosApp/` 无一处 `try!` / `as!` / 强制解包 / `fatalError`，无 `WKWebView`、无 `UserDefaults` 存密钥），架构上正确复用了 `:shared` 的 `MemoDestinationStateMachine` 而不是在 Swift 里重写。主要问题集中在**编辑器的附件与草稿丢失**、**ATS 全关导致的令牌明文风险**、**登录前 host 未归一化**、**导航栈无限增长**，以及**iOS 侧完全没有测试**。

---

## 一、高危（High）

### H1. 编辑已有笔记时新增的附件会被静默丢弃（服务器上产生孤儿资源）

调用链：

1. `MemoEditorSheet.attachPhoto` 上传文件并把 id 追加进 `attachedResourceIds`（`MemoEditorSheet.swift:285-302`）。
2. 保存时 `.own` 分支走 `facade.updateMemo(...)`（`MemoEditorSheet.swift:250-258`），**没有 resources 参数**。
3. `IosAppFacade.updateMemo` 也没有暴露 resources（`IosAppFacade.kt:384-407`），尽管底层 `AbstractMemoRepository.updateMemo` 是支持的（`AbstractMemoRepository.kt:26`：`resources: List<ResourceEntity>? = null`）。
4. `SyncingRepository.updateMemo` 在 `resources == null` 时整段跳过资源处理（`SyncingRepository.kt:192`）。

结果：文件已经上传到服务器、UI 上也显示了附件徽章，但保存后笔记并没有附件，资源成为孤儿。

同时 `MarkdownToolbar(allowsPhotos: sharedMemo == nil)`（`MemoEditorSheet.swift:135`）对 `.own` 编辑态是 `true`，所以这条路径完全可达。另外 `.own` 编辑态下 `attachedFilenames` 从未被填充（只有 `.other` 分支填了，`MemoEditorSheet.swift:180`），**已有附件在编辑界面根本不显示**。

修复建议：
- 在 `IosAppFacade.updateMemo` 增加 `resourceIdentifiers` 参数并透传给 `repo.updateMemo(resources = ...)`；
- `initializeEditor` 中为 `.own` 分支同时填充 `attachedResourceIds` 与 `attachedFilenames`（来自 `memo.resources`）；
- 短期兜底：把 `allowsPhotos` 改成 `editingMemo == nil`，先关掉这个坏路径。

### H2. 编辑器内容可被一次下滑手势清空，且 iOS 侧没有自动保存

- `MemoEditorSheet` 以 `.sheet` 呈现（`MemosFeedView.swift:151`、`MemoMenuItems.swift:48`），既没有 `.interactiveDismissDisabled()`，也没有任何"未保存"确认弹窗。
- `handleClose()`（`MemoEditorSheet.swift:224-229`）在状态机 Ready 时直接 `dismiss()`。
- **下滑关闭 sheet 完全绕过 `handleClose()`**，内容直接丢失。
- 没有 `scenePhase` 观察者，App 退到后台不会落盘。

对照 Android：`.agents/skills/verify-memo-destination/SKILL.md:26` 明确写了 Android 有 autosave `LaunchedEffect` 和 `ON_STOP` observer 两条兜底保存路径。iOS 两条都没有。这违反 `PRODUCT.md:44` 的产品原则 #4（"Keep personal capture useful without connectivity or a server"）。

修复建议：加 `isDirty` 标记 → `.interactiveDismissDisabled(isDirty)` + `confirmationDialog`；并/或按 `accountKey + space` 持久化草稿；在 `KubusApp` 里加 `scenePhase` 观察，`.background` 时落盘。

### H3. ATS 被整体关闭 + 接受 `http://` host，访问令牌可能明文出网

- `Info.plist:28-32` 与 `project.yml:46-47` 都设置了 `NSAllowsArbitraryLoads = true`，全 App 关闭 App Transport Security。
- `IosAppFacade.normalizeHost`（`IosAppFacade.kt:498-506`）只在缺少 scheme 时补 `https://`，**用户显式输入 `http://` 会被原样保留**。
- `HostScopedAuthPlugin`（`IosHttpClientFactory.kt:21-37`）按 scheme+host+port 匹配后附加 `Authorization: Bearer <token>` —— 匹配 `http` 同样成立。
- `KubusAttachmentLoader.loadData`（`AttachmentSupport.swift:110-116`）也是同样的 host 比对逻辑，同样不区分 scheme。

净效果：一个长期有效的 Memos access token 可以走明文 HTTP 出网；`NSAllowsArbitraryLoads` 还顺带取消了所有附件下载的 TLS 要求。

需要说明的是，令牌作用域限定这块**做得是对的**（见"值得肯定的部分"），问题纯粹在于允许了明文信道。

修复建议：
- 去掉 `NSAllowsArbitraryLoads`。如果确实要支持自建服务器（私有 CA / 内网 http），改用窄范围的 `NSExceptionDomains`，而不是全局放开；
- 登录时对 `http://` 明确警告或拒绝，至少要求一次"我知道这不安全"的显式确认；
- `normalizeHost` 里把 scheme 判断和策略判断放在一起，避免两处逻辑漂移。

### H4. host 不带 scheme 时登录被彻底卡死

- `LoginView.submit` 先用**原始输入**调用 `store.facade.checkLoginCompatibility(host: host)`（`LoginView.swift:122`）。
- `IosAppFacade.checkLoginCompatibility` **不做归一化**（`IosAppFacade.kt:117-128`），而 `loginWithAccessToken` 是先 `normalizeHost` 再检查的（`IosAppFacade.kt:137-138`）。两个入口不一致。
- 往下走：`AccountService.checkLoginCompatibility`（`AccountService.kt:333-334`）→ `detectAccountCaseAndVersion(host)` → `createMemosV0Api(host, null)` → `createMemosHttpClient` → `defaultRequest { url("memos.example.com/") }`（`KtorClientFactory.kt:34-35`）。Ktor 会把无 scheme 的字符串当路径处理，探测必然失败。
- 失败被 `catch (e: Throwable)` 吞掉，返回 `IosLoginCheckResult("unsupported", e.message)`，UI 显示 `errorMessage` 并 `return`（`LoginView.swift:127-130`）。

结果：用户**永远走不到** `loginWithAccessToken`，而后者本来是能成功的。输入框占位符 `https://memos.example.com`（`LoginView.swift:46`）反而在暗示可以只填域名。

修复建议：把归一化收敛到 `IosAppFacade.checkLoginCompatibility` 内部（单一归一化点），或让 `LoginView` 在两个调用前都先归一化。前者更好，因为 facade 是边界。

### H5. `MainShellView` 导航栈无限增长

```swift
@State private var path: [Page] = [.feed]   // MainShellView.swift:9
...
Button {
    store.selectSpace(space)
    path.append(.feed)                       // MainShellView.swift:93-95
}
```

根视图是 `library`，`.feed` 是压栈进去的。每点一次 Space / Personal 就 **append** 一个新的 `.feed`，而不是替换。

后果：点 N 次后返回栈深 N 层，返回按钮要一路穿过 N 个过期的 feed；N 个 `MemosFeedView` 实例同时存活，每个都在 body 里从 store 重新推导 `items`（叠加 L9 的 O(N) 计算）。

修复建议：`path = [.feed]`（替换而非追加）；或者把 feed 作为根视图，Space 切换只改 `store.selectedSpace` 而不产生新的导航层级 —— 后者更符合"库 → 空间"的信息架构。

---

## 二、中危（Medium）

### M1. iPad 上 `UIActivityViewController` / `UIPrintInteractionController` 缺少 popover 锚点

`project.yml:12` 设了 `TARGETED_DEVICE_FAMILY: "1,2"`，App 会在 iPad 上运行。

- `MemoShareSheet`（`MemoMenuItems.swift:96-104`）把 `UIActivityViewController` 塞进 SwiftUI `.sheet`，没有设置 `popoverPresentationController.sourceView`。
- "Print" 直接 `printer.present(animated: true, completionHandler: nil)`（`MemoMenuItems.swift:79-83`），没有 `barButtonItem` / `presentationRect`。

这两处都是 iPad 上经典的崩溃/卡死路径。同一份代码里 `AttachmentLightboxView` 用的 `ShareLink`（`AttachmentSupport.swift:430`、`458`）是正确做法。

修复建议：在 iPad 上实测复现；确认后要么补 popover 锚点，要么统一改用 `ShareLink`。

### M2. `MemosFeedView` 在同一个视图上叠了三个 `.sheet`

```swift
.sheet(isPresented: $composing) { ... }      // MemosFeedView.swift:151
.memoPresentations(store: store, state: $menu)  // :152 → 内部又加两个 .sheet
```

`memoPresentations` 追加了 `.sheet(item: state.export)` 和 `.sheet(item: state.editing)`（`MemoMenuItems.swift:47-48`）。SwiftUI 对挂在同一视图上的多个 presentation modifier 支持并不可靠：一个可能遮蔽另一个，两个也可能同时尝试呈现。

修复建议：用一个 enum 驱动的单一 `.sheet(item:)` 统一三种呈现；或者把它们分散挂到层级中不同的子视图上。

### M3. Keychain 封装泄漏 CF 对象，且忽略 `SecItemAdd` 返回值

`IosTokenStorage.kt`：

- `createBaseQuery` 用 `CFDictionaryCreateMutable`（Create Rule，调用方持有）+ 对 service/account 各调一次 `CFBridgingRetain`（`:91-92`），`saveToken` 里对 tokenData 再调一次（`:55`）。**没有任何一处 release**。每次 `saveToken` / `getToken` / `removeToken` 都泄漏一个可变字典加 2–3 个桥接对象。而 `getToken` 在 `parseAccountWithSecureToken`（`AccountService.kt:489`）里每次解析账号都会调用。
- `SecItemAdd(query, null)` 丢弃了 OSStatus（`:57`）。写入失败（设备锁定、`removeToken` 只删了一半后撞上 `errSecDuplicateItem`、Keychain 不可用）是完全静默的：用户看到"登录成功"，令牌其实没落盘，下次启动账号就没了。

修复建议：`CFRelease` 字典（或改用自动释放的桥接方式构造）；检查并记录每一个 OSStatus；`saveToken` 失败时让登录流程返回失败而不是静默成功。

值得肯定：`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` 的选择是对的，也没有设 `kSecAttrSynchronizable`，令牌不会进 iCloud 钥匙串同步。

### M4. 附件文件名未做净化就拼进临时目录路径

```swift
let safeName = item.filename.isEmpty ? "\(item.id).bin" : item.filename   // AttachmentSupport.swift:164
let target = FileManager.default.temporaryDirectory
    .appendingPathComponent("\(item.id)_\(safeName)")                     // :165-166
```

`item.filename` 来自服务器。含 `/` 或 `..` 时 `appendingPathComponent` 会老老实实创建中间层级，写出预期的 temp 路径之外。被攻陷或恶意的 Memos 服务器控制这个值。

对照 Kotlin 侧：`IosFileStorage.saveBytes` 至少做了 `filename.replace("/", "_")`（`IosFileStorage.kt:50`）—— 虽然它同样漏了 `..`。

修复建议：`URL(fileURLWithPath: filename).lastPathComponent` 取 basename，再剔除控制字符，兜底用 `item.id`。顺手把 `IosFileStorage` 的净化也补齐。

### M5. 附件图片缓存可能跨账号串图，且没有按字节设上限

```swift
let cacheKey = "\(item.id):\(item.localUri ?? item.uri)" as NSString   // AttachmentSupport.swift:135
imageCache.countLimit = 120                                            // :49
```

- key 里没有 host / accountKey。资源 id 是**每台服务器各自编号**的，两个账号完全可能产生相同 key 但内容不同 → 切换账号后看到上一个账号的图。
- 只有 `countLimit`，没有 `totalCostLimit`。120 张全分辨率 `UIImage` 的字节数是不可控的，内存压力下不会按预期被裁剪。

修复建议：key 里加入 accountKey（或直接用解析后的绝对 URL）；`setObject` 时传 `cost: data.count` 并设 `totalCostLimit`。

### M6. `SpaceConflictResolverView` 每次 Apply 会重跑三向合并最多 4 次，且用户看到的和实际解决的可能不是同一份

`mergeResult` 是计算属性，每次都跨 FFI 调 `store.facade.mergeSpaceConflict`（`SpaceConflictResolverView.swift:15-21`）。它在 `body`（`:31`）里被求值一次，然后在 `applyResolution` 里又被求值：`:104` 的循环、`:110` 的 `mergeResult:` 实参、以及 `resolveSpaceConflict` 内部。

除了开销，这更是**正确性风险**：最终解决用的是一个和用户当时看到的**不同的合并实例**。如果 sheet 打开期间有一次同步落地改动了 `entity.content` / `conflictRemoteContent`，hunk 下标就会错位，用户选的"Server"/"Mine"会被静默应用到错误的段落上。

修复建议：视图出现时把合并结果算一次存进 `@State`，之后只对这个存好的值做解决；需要刷新时显式重算并重置 `choices`。

### M7. 共享层文案在 iOS 上只有英文

`KubusAppStore.swift:71` 传入的是 `DefaultAppStrings.shared`，而 `DefaultAppStrings`（`AppStrings.kt:32-59`）是硬编码英文。Android 侧注入的是资源驱动的 `AndroidAppStrings(context)`（`PlatformModule.kt:91-92`）。

于是所有经 `IosSimpleResult.errorMessage` 冒出来的服务器/同步错误 —— "Invalid Access Token"、"Your access token is invalid…"、"Memo not found"、"Sync finished with partial failures"、版本警告 —— 在 zh-Hans 下全是英文，尽管 `CFBundleLocalizations` 声明了 `zh-Hans` 且 UI 层的 `zh-Hans.lproj/Localizable.strings` 是完整的。

另外有 4 条文案绕过了 `AppStrings` 机制，直接硬编码在 facade 里：
- `"Unable to connect to server"`（`IosAppFacade.kt:126`）
- `"Login failed"`（`:196`）
- `"Offline or local account"`（`:431`）
- `"Comments require a server connection"`（`:445`）

修复建议：新增 `IosAppStrings`，通过 `NSLocalizedString` / `Bundle.main.localizedString` 解析；把上述 4 条收进 `AppStrings` 接口。

### M8. 若干面向用户的 Swift 字符串在两份 `.strings` 里都缺失

未本地化（zh-Hans 下会显示英文）：

| 字符串 | 位置 |
|---|---|
| `"Unsupported Memos server version."` | `LoginView.swift:128` |
| `"Sign in failed."` | `LoginView.swift:141` |
| `"Unable to post comment. Check your connection."` | `CommentSheetView.swift:107` |
| `"This Space memo was edited both on this device and on the server…"` | `SpaceConflictResolverView.swift:27` |
| `"CONFLICT #\(index + 1)"` | `SpaceConflictResolverView.swift:70` |
| `"Choice"`（Picker 无障碍标签） | `SpaceConflictResolverView.swift:83` |
| `"Active Account"` | `MeView.swift:13` |
| `"Remove"` | `MeView.swift:80` |
| `"https://memos.example.com"`（占位符） | `LoginView.swift:46` |

反向问题 —— 两份 `.strings` 里的死键：`"Memos"`、`"Me"`、`"Sync"`、`"Syncing…"`、`"Sync Status"`、`"Space"`、`"Words"`、`"No Notes in %@"`、`"Pull to refresh or post a shared note to this Space."`。

最后两条指向一个**功能缺失**：Space feed 的空状态用的是通用的 "No Notes Yet / Tap New Memo to capture your first note."（`MemosFeedView.swift:76-77`），而专门为 Space 写好的文案没被用上。

### M9. 删除账号是不可逆操作，却没有任何确认

`MeView.swift:77-81` 的 swipe action 直接调 `facade.removeAccount(accountKey:)`。这会删掉账号、钥匙串里的令牌，以及 `IosFileStorage.deleteAccountFiles` 下所有缓存资源。

对比：删除单条笔记是有确认弹窗的（`MemoMenuItems.swift:49-57`）。删除整个账号反而没有。

修复建议：走 `.confirmationDialog`，并说明会丢失什么。

### M10. 没有模拟器 framework 路径，Xcode 工程只链接设备切片

`shared/build.gradle.kts:21-22` 同时声明了 `iosArm64()` 和 `iosSimulatorArm64()`，但 `project.yml:59` 硬编码了：

```
../shared/build/bin/iosArm64/$(KUBUS_FRAMEWORK_DIR)/KubusShared.framework
```

任何 `iphonesimulator` 构建都会去链接一个 arm64 **设备**静态 framework → 链接失败。iOS 开发被迫只能在真机上做，也直接堵死了基于模拟器的 UI 测试（见 M12）。

（顺带确认一个**不是**问题的点：`isStatic = true`（`build.gradle.kts:26`），所以 `embed: false` 是正确的，不会有 dyld 启动崩溃。）

修复建议：按 SDK 选择目录 —— 用分 configuration 的 `FRAMEWORK_SEARCH_PATHS`，或 XcodeGen 的 `settingGroups` 基于 `EFFECTIVE_PLATFORM_NAME` 切换；CI 里补 `linkDebugFrameworkIosSimulatorArm64`。

### M11. CI 把 Debug 构建当分发产物，且不跑任何测试和 lint

`.circleci/config.yml`：
- `:44` 跑 `linkDebugFrameworkIosArm64`
- `:65` 用 `-configuration Debug` 构建
- 产物被发布到公开的 `ios-dev` GitHub Release 和 BariStore 的 `apps.json` 源（`.github/workflows/ios-ci.yml:197-211`）

`project.yml:16-17` 定义了映射到 `releaseFramework` 的 Release configuration，scheme 的 `archive` action 也指向 Release（`:69-70`）—— **但没有任何流程走过它**。也就是说 release 路径（不同的 framework 目录、优化等级、`SWIFT_OPTIMIZATION_LEVEL`）完全未经验证。

工作流只有 `xcodebuild clean build`：没有 `test`，没有 SwiftLint / SwiftFormat，没有模拟器 destination。

供应链方面：发布的 IPA 在 `apps.json` 里没有 checksum 也没有签名，任何有 release 写权限的人都能替换掉第三方商店指向的资产。

另外 `.github/workflows/ios-ci.yml:107-112` 的轮询 `while` 循环没有最大迭代次数，CircleCI 状态若长期停在 `running` 会一直转到 job 超时。

修复建议：加一个 Release configuration 的 job 并把它设为合并门禁；随 IPA 一起发布 SHA-256；给轮询加上限。

### M12. iOS 侧的"发布位置就绪"不变量完全没有自动化测试

`.agents/skills/verify-memo-destination/SKILL.md` 建模的只是 Compose 编辑器（`MemoInputPage.kt`、`MemoInputComponents.kt`），并且明确声明"does not verify Compose scheduling, process recreation, account switches…"。Android 的返回键派发由 `UiComponentsTest.backWaitsForTheRememberedSpaceBeforeSaving` 覆盖。

`MemoEditorSheet.swift:186` 注释声称"Enforce verify-memo-destination invariant via :shared's MemoDestinationStateMachine"。共享状态机确实被真实复用了（这点很好），但**契约的 Swift 那一半没有任何测试**：`project.yml` 里没有测试 target，`iosApp/` 下没有任何测试文件。

具体未被验证的点：Post/Close 是否始终受 `destinationReady` 约束；`stateMachine` 是否在第一个 `await` 之前装好；有没有任何路径会在 `state == .Resolving` 时调到 `saveMemo()`。

我已经手工推演过一遍，**当前实现是正确的**：
- `stateMachine = machine`（`:189`）在 `await spacesForEditor`（`:195`）之前赋值，所以解析窗口内 `handleClose()` 会正确排队 EXIT 而不是直接关闭；
- `machine.resolve(...)` 无条件把 state 置为 `Ready`（`MemoDestinationStateMachine.kt:99-102`），所以 `:201` 的 `as? MemoDestinationStateReady` 必然成功，`:205` 的 `destinationReady = true` 是安全的；
- `spacesForEditor` 抛错或返回 nil 时 `available == nil`，状态机保留 rememberedSpace（`:86-88`），符合"网络失败保留记忆空间"的约定；
- `destination == nil`（个人 feed）时走账号默认可见性，符合约定。

但存在一处**已经显现的不对称**：`initializeEditor` 处理了 `case .submit`（`:208-209`），而 Post 按钮是 `.disabled(!destinationReady)`（`:159`），所以 `QueuedEditorAction.SUBMIT` 永远排不进去 —— 这个分支是死代码。Android 的模型是**故意允许**排队 submit 的。要么在解析期间放开 Post（依赖队列），要么删掉这个分支。

修复建议：加 XCTest target，为 store/facade 引入协议接缝，让 `MemoDestinationStateMachine` 的交互可以被确定性驱动；同时更新 skill 的 scope 说明，明确写出 SwiftUI 编辑器未被验证。

### M13. `nonisolated(unsafe)` 关掉了 flow handle 上的竞态检查

```swift
@ObservationIgnored nonisolated(unsafe) private var handles: [KubusFlowHandle] = []  // KubusAppStore.swift:66

deinit {
    handles.forEach { $0.cancel() }   // :78-80
}
```

`deinit` 是 nonisolated 的，它读 `handles`，而 `startObserving()` 在 main actor 上往里 append。`nonisolated(unsafe)` 恰好静音了本来能抓到这一点的那条诊断。

叠加 `SWIFT_STRICT_CONCURRENCY: "minimal"`（`project.yml:55`）—— 在 `SWIFT_VERSION: "6.0"` 下这个设置最好是无效项，最坏情况是表明了想削弱检查的意图 —— 这个 App 几乎没有享受到 Swift 6 的数据竞争安全。

实践中 store 与 App 同生命周期，`deinit` 永远不会执行，所以现在是靠运气而不是靠设计。

修复建议：`handles` 在 `init` 里就已经填满了（`startObserving()` 从 `init` 调用），把它改成 `let`，去掉 `nonisolated(unsafe)`；`deinit` 里用 `MainActor.assumeIsolated`，或者干脆挪到一个显式的 `shutdown()`。

### M14. Kotlin flow 回调从非隔离闭包修改 `@Observable` 状态

`IosSharedGraphFactory.watch` 在 `Dispatchers.Main` 上 launch 并调用 `onEach(value)`（`IosSharedGraphFactory.kt:98-103`）。Swift 侧 `startObserving()` 里的那些闭包（`KubusAppStore.swift:197-245`）是普通的 `(T) -> Void`，**不是 `@MainActor`**。

现在能work，纯粹因为 Kotlin 恰好在主队列上派发。Swift 类型系统里没有任何东西强制这一点，而 `SWIFT_STRICT_CONCURRENCY: minimal` 把这个违规藏起来了。

修复建议：在 Kotlin/Swift 边界把闭包标注为 `@MainActor`，或在闭包内部 `MainActor.assertIsolated()`。

### M15. `IosSharedGraphFactory.mainScope` 是永不取消的全局 scope

```kotlin
private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)  // :43
```

这是 `object` 级别的 scope，与进程同生命周期。`KubusFlowHandle.cancel()` 能取消单个 job，但 `SupervisorJob` 和 scope 本身按设计就是泄漏的；将来任何 `watch*` 调用方一旦丢掉 handle，collector 就永久泄漏。

修复建议：把 scope 绑到 graph 实例上，或在文档里写明 handle 必须被持有并取消。

### M16. 错误只在 feed 页面可见，且后台同步成功后不会清除

- `store.errorBanner` 只由 `MemosFeedView.errorCard` 渲染（`MemosFeedView.swift:74`）。从 `MainShellView` 菜单（`:20-22`）、其下拉刷新（`:89`）、或 `MeView` 的"Sync Now"（`:36`）触发的同步，产生的 banner 用户根本看不到，除非专门走进 feed。
- `watchSyncStatus` 在失败时设置 `errorBanner`，但在后续**后台**成功时从不清除（`KubusAppStore.swift:240-244`）—— 只有显式的 `sync()` 路径会清（`:264`）。一条过期错误可能无限期挂着。

修复建议：把 banner 提到 shell 层；`status.errorMessage == nil` 时清除。

### M17. 完全没有 `scenePhase` 处理

没有任何地方观察 `@Environment(\.scenePhase)`。回到前台不刷新，进入后台不落盘。Android 有 `ON_STOP` 保存观察者（见 skill 文档），iOS 没有对应物 —— 这直接放大了 H2。

修复建议：在 `KubusApp` 里加 `scenePhase` 观察者，`.active` 时触发 `store.sync()`，`.background` 时持久化打开着的编辑器草稿。

---

## 三、低危（Low）

### L1. `attachPhoto` 硬编码 JPEG

`MemoEditorSheet.swift:287-294`：文件名 `photo_XXXX.jpg`、`mimeType: "image/jpeg"`，但数据来自 `PhotosPickerItem.loadTransferable(type: Data.self)`，可能是 PNG 或 HEIC。被错误标注的 MIME 会让服务器和客户端都处理不当。临时文件也从不清理，每次附加都往 `tmp/` 里漏一个。

修复：用 `item.supportedContentTypes.first` 推导 UTType → 扩展名和 MIME；上传后删除临时文件。

### L2. `AttachmentLightboxView` 每个附件下载两次

`.task(id: item.id)`（`AttachmentSupport.swift:481-496`）先 `loadImage`，然后**无条件**再 `writeTempFile` —— 即使图片已经在缓存里。`writeTempFile` 只在 `localUri` 命中时短路，否则重新走网络。临时文件也从不清理，每开一次 lightbox 累积一个。

修复：让图片和分享文件复用同一份 `Data`；`onDisappear` 时清理。

### L3. Release 构建里仍在 `NSLog`，且记录完整 URL

- `IosKubusLogger` 所有级别都无条件走 `NSLog`（`IosKubusLogger.kt:6-18`）。
- `KubusAttachmentLoader` 在失败时记录 `url.absoluteString`（`AttachmentSupport.swift:104`、`120`、`125`）。

如果某个 Memos 部署把令牌放在 query 参数里，它就会进统一日志 —— 连着设备用 Console.app 可读，sysdiagnose 也会抓取。

修复：改用 `os.Logger` 并对 URL/标识符标 `privacy: .private`；详细日志用 `#if DEBUG` 包起来。

### L4. 本地数据没有显式文件保护，且全部进 iCloud 备份

`IosFileStorage.defaultAppSupportDirectory()` 创建 `Application Support/Kubus`（`IosFileStorage.kt:95-112`），里面放着 `Kubus.db`（明文 SQLite，含全部笔记内容）、`settings_v3.json`、`resources/`。

- 没有设 `NSURLIsExcludedFromBackupKey` → 可重新下载的服务器附件会撑大每一次 iCloud 备份；
- 没有设 `NSFileProtectionComplete` → 数据库在首次解锁后即可读，而不是仅在解锁状态下可读。

令牌本身保护得当（见 M3 末尾）。

修复：把 `resources/` 标记为不参与备份；对不需要后台访问的 DB 和 settings 设 `.completeFileProtection`。

### L5. App 图标配置有歧义

`project.yml:52` 设了 `ASSETCATALOG_COMPILER_APPICON_NAME: AppIcon`，但 `Assets.xcassets` 里只有 `Classic.appiconset` —— **不存在 `AppIcon.appiconset`**。这个名字大概是指向独立的 Xcode 26 `Resources/AppIcon.icon`（Icon Composer）资产。

如果这个解析没生效，App 就会没有图标（App Store 拒审）。同时 `Classic.appiconset`（两张 1024px PNG，浅色 + 深色，无 tinted 变体）成了死重。

修复：验证构建出的 `.app` 里有有效图标，然后删掉没用到的那个资产。

### L6. `Info.plist` 既被生成又被提交，两者已经漂移

`project.yml:31-48` 声明了 `info:` 块，这会让 XcodeGen 在每次 `xcodegen generate` 时**生成** `Kubus/Info.plist`，覆盖已提交的文件。

它们已经不一致了：`project.yml` 产出 `UILaunchScreen: { UIColorName: "" }`，而已提交的 `Info.plist:35-36` 是空的 `<dict/>`。

修复：要么提交生成物并加进 `.gitignore` 之外的说明，要么去掉 `info:` 块、把仓库里的 plist 当唯一真源。

### L7. `NSPhotoLibraryUsageDescription` 是多余的

`project.yml:48` / `Info.plist:33-34` 声明了相册访问权限，但附件走的是 `PhotosPicker` / `PHPickerViewController`，它在进程外运行，**不需要**任何 usage description。

运行时无害，但这是一条与实际行为不符的隐私声明，可能引来审核问询。

### L8. 版本与元数据漂移

- iOS 是 `2.5.0` (build 61)，而仓库里已经有 `kubus-v2.5.1.apk`；
- `README.md` 完全没提 iOS App（grep `iOS|iosApp|Xcode|TestFlight|App Store` 零命中）；
- `project.yml:6` 写 `xcodeVersion: "26.0"`，CI 跑的是 `xcode: "27.1.0"`（`.circleci/config.yml:6`）；
- `deploymentTarget: iOS 26.1` 排除了目前市面上几乎全部设备。为了 `glassEffect` / `@concurrent` 这是合理选择，但它应该是一个被明确写下来的产品决策，而不是巧合。

### L9. 视图 body 里反复做 O(N) 工作

- `KubusAppStore.activeFeedTags`（`:123-145`）对**每条笔记**调一次 `facade.extractTags(markdown:)` —— 每次都是一趟 Kotlin/Native 边界穿越。`filteredPersonalMemos`（`:152-167`）和 `filteredSpaceFeedItems`（`:169-195`）同样对每条笔记调 `facade.memoHasTag`。这两条路径在选中某个 tag 时都能从 `MemosFeedView.body` 到达（`:56`、`:58`、`items`），于是**每次重渲染都要跨 FFI 重扫整个库**。
- `allSpaceMemos`（`:49-53`）每次访问都全量过滤缓存，而它被 `libraryItems`、`filteredSpaceFeedItems`、`SearchView.attachmentResults`、`MemoDetailView.current` 反复调用。
- `SearchView.memoResults` / `attachmentResults`（`:142-209`）是计算属性，每次按键都在 main actor 上重建字典并跑 `facade.searchMemos`。
- `ActivityStats(store.memos)` 在 `InsightsView.body`（`:117`）**和** `MainShellView.library` body 里的 `InsightsPreview`（`:55`）各重建一次 —— 每次渲染都是完整分组加三趟 streak 计算。
- `SpaceConflictResolverView.mergeResult`（见 M6）。

修复：把派生集合缓存到 `@ObservationIgnored` 状态里，只在 `memos` / `spaces` 变化时更新；把搜索和统计移出 main actor。

### L10. `MarkdownTextView` 从不刷新 editor 的 `onChange` 闭包

`makeUIView` 一次性捕获 `[binding = $text]`（`MarkdownEditor.swift:87`），`updateUIView` 只调 `display`。如果 SwiftUI 曾针对不同的 binding 重建这个 representable，编辑就会写进过期的那个。

今天风险很低（每个编辑器 sheet 一个实例），但是个潜在的坑。

### L11. `watchSpaceMemos` 忽略 MemosV0 账号

`IosSharedGraphFactory.watchSpaceMemos` 只映射 `Account.MemosV1`，其余一律 `flowOf(emptyList())`（`:84-89`）。如果 Spaces 确实是 V1 独有，这是对的 —— 但没有任何注释说明，V0 账号会静默得到一个空库。

### L12. `IosHttpClientFactory.activeHost` / `activeAccessToken` 是无同步的可变状态

两个普通 `var`（`:40-43`），由 `onActiveAccountChanged` 写、由 Swift 经 `facade.activeAccessToken()` 在 main actor 上读。没有 `@Volatile` 也没有锁。在 Kotlin/Native 新内存模型下这不会崩，但跨线程可见性没有保证。

---

## 四、值得肯定的部分

审计里同样重要的是确认哪些地方做对了，避免后续重构把它们改坏：

- **令牌作用域限定正确**。`HostScopedAuthPlugin`（`IosHttpClientFactory.kt:25-36`）按 protocol + host + port 三元组比对后才附加 `Authorization` 头；`KubusAttachmentLoader.loadData`（`AttachmentSupport.swift:111-116`）独立做了同样的比对，还额外用 `effectivePort` 处理了默认端口。两者都能正确阻止令牌在跨域重定向时泄漏。
- **令牌没有进持久化配置**。`Account.toPersistedUserData` 把 `accessToken` 置空（`AccountService.kt:498-516`），只有 `parseAccountWithSecureToken`（`:487-496`）从 Keychain 回填。`settings_v3.json` 里没有明文令牌。
- **Keychain 属性选择得当**：`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`，未设 `kSecAttrSynchronizable`。
- **`iosApp/` 全目录零强制解包**：grep `try!|as!|fatalError|\)!|\]!` 无命中。错误一律走 `try?` + `IosSimpleResult` 或 do/catch。
- **没有 `WKWebView`、没有 `UserDefaults` 存敏感数据、没有 `UIPasteboard` 读取** —— 常见的 iOS 隐私/注入面都不存在。
- **共享状态机是真复用而非重写**。`MemoEditorSheet` 直接用 `:shared` 的 `MemoDestinationStateMachine`，Swift 侧只负责 UI 门控。我手工推演了 Post/Close/解析窗口三条路径，当前实现符合不变量（详见 M12）。
- **`SyncingRepository.updateMemo` 用了 compare-and-set**（`insertMemoIfUnchanged`，`SyncingRepository.kt:190`），避免 push reconcile 落在读写之间时被过期副本覆盖 —— 注释也解释清楚了为什么。
- **`space = null` 的语义是安全的**。我专门核对过：iOS 编辑时传 `spaceName: nil` 不会把笔记从 Space 里踢出去 —— `SyncingRepository.kt:183` 回落到 `existingMemo.space`，`MemosV1Repository.kt:334-336` 只在 `space != null` 时才把它放进 updateMask。
- **`LocatedMemo.init?` 校验经纬度范围**（`PlacesView.swift:30-32`）后才构造坐标，服务器给的脏数据不会进 MapKit。
- **无障碍做得一致**：44pt 命中区（`MemoCard.swift:23`、`MarkdownToolbar.swift:72`、`MeView`、`SearchView` 等）、`accessibilityLabel` / `Value` / `Hint` 齐备（`MemoMarkdown.swift:60-66`、`MemoCard.swift:93-94`）、`accessibilityReduceMotion` 被真实尊重并关掉弹簧动画（`MemoMarkdown.swift:57`、`MemoCard.swift:68`、`SearchView.swift:135`）。
- **`CommentSheetView` 正确遵守产品原则 #4**：只在服务器返回 `success` 后才 `onPosted()` + `dismiss()`（`:103-108`），代码里也留了注释说明意图。
- **`MarkdownEditor` 处理了 IME 组合输入**：`display` 和 `shouldChangeTextIn` 都检查 `markedTextRange`（`:14`、`:30`），中文/日文输入法下不会被外部更新打断。`SearchView` 的 `MemoSearchField` 同样处理了（`:50`、`:82`）。

---

## 五、建议的修复顺序

**第一批（阻塞发布）**
1. H4 —— 登录 host 归一化。一行改动，解锁一整类用户。
2. H1 —— 编辑态附件丢失。数据正确性问题，且已经在服务器上产生孤儿资源。
3. H3 —— 关掉 `NSAllowsArbitraryLoads`，对 `http://` 加确认。
4. H5 —— `path.append(.feed)` 改替换。

**第二批（发布前）**
5. H2 + M17 —— 草稿/自动保存 + `scenePhase`。这两个应该一起做。
6. M3 —— Keychain 的 CF 泄漏和 OSStatus 检查。
7. M4 + M5 —— 文件名净化、缓存 key 加 accountKey。
8. M1 + M2 —— iPad popover 与多重 sheet（需先在设备上复现）。

**第三批（质量与工程化）**
9. M12 + M10 + M11 —— 测试 target、模拟器 framework、Release configuration 的 CI job。这三项互相依赖：没有 M10 就没有模拟器测试，没有 M11 就没有 release 路径验证。
10. M7 + M8 —— 本地化补全（`IosAppStrings` + 缺失键 + Space 空状态）。
11. M6 + L9 —— 把派生计算和合并结果缓存起来。
12. M13 + M14 + M15 —— 并发隔离收紧。
13. 其余 L 级项。

---

## 六、审计方法与局限

- 全部结论基于源码静态阅读，逐条附带 `文件:行号`。
- **未执行任何构建、测试或运行时验证**：本次会话的 shell 沙箱不可用（`sandbox architecture injector failed: status=exit code: 1460`），且这是 Windows 主机，无法运行 `xcodebuild` / `gradlew`。
- 因此以下条目明确标注为"需实测确认"：M1（iPad popover 崩溃）、M2（多重 sheet 遮蔽）、L5（图标解析）。
- M12 中关于状态机的正确性结论来自对 `MemoEditorSheet.initializeEditor` / `handleSubmit` / `handleClose` 与 `MemoDestinationStateMachine` 的手工路径推演，**不是**形式化验证结果。仓库里的 `verify-memo-destination` skill 自带一个模型检查器（`.agents/skills/verify-memo-destination/scripts/check.py`），但它只建模 Compose 编辑器，本次也未能运行。
- 未审计 `shared/src/commonMain/` 的业务逻辑本身（同步、冲突合并、Memos API 客户端），只在追踪 iOS 侧调用链时读取了相关片段。
