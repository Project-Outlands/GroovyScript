# Java 25 + Groovy 6 + Outlands 移植设计

> 状态：设计稿（未实施）
> 范围：运行时平台、派发层、LSP、重载、脚本级 mixin 支持
> 本文所有"已验证"结论都来自对 Groovy 4.0.30 / 6.0.0 字节码（`javap`）与 Outlands / Foundation 源码的核对，验证方法见附录 A。

---

## 0. 结论摘要

| 决策 | 结论 | 状态 |
|---|---|---|
| 运行时 | Java 25，放弃 Java 8 支持，产出独立 artifact/版本线 | 建议 |
| 语言 | Groovy 6.0.x（JDK 17+，官方支持到 JDK 25） | 建议 |
| 构建 | 删 Jabel + `java-8-unsupported-shim`，`release = 25` | 待定（见 2.2） |
| 派发层 | groovy mixin 9 → 3（目标）；用 `CompilationUnit#setClassNodeResolver` 替掉 2 个 | 建议 |
| 类索引 | 改用 Outlands `LoadIndex`，删除 ClassGraph | 建议 |
| 命名空间 | **SRG 为身份，MCP 为别名**；索引记录只存 SRG | 已定（与 Outlands `MemberRef` 一致） |
| LSP | 索引落盘 → 支持独立进程 LS；游戏内模式降级为 live 增强 | 建议 |
| 重载 | 幂等 + 批量；吃 Groovy 6 的 per-class indy 失效 | 建议 |
| 脚本级 mixin | 可行但只能启动期、不可 reload；另配 `Instrumentation.retransform` 覆盖可 reload 的"改行为" | 建议 |

---

## 1. 现状（as-is）

| 项 | 现状 |
|---|---|
| 构建目标 | `options.release = 8` + Jabel（Java 16 语法 → Java 8 字节码）+ `me.eigenraven.java8unsupported` |
| 发布元数据 | CurseForge `javaVersions = VERSION_1_8` |
| Groovy | `gradle.properties: groovy_version = 4.0.30`，shade 进 jar，不 relocate |
| Mixin 载体 | MixinBooter `zone.rong:mixinbooter:11.18`，`IEarlyMixinLoader` + `@Pseudo` + `remap = false` |
| groovy mixin | `mixin.groovyscript.json` 中 `groovy.*` 共 **9 个**（见 4.1） |
| LSP 索引 | `GroovyScriptLanguageServerContext` 里一个长期驻留的 `ClassGraph.ScanResult` |
| LSP 同步 | `TextDocumentSyncKind.Full`，`didChange` 立即整份重编译 |
| LSP 补全 | `Completions(1000)`，`CompletionOptions(false, …)`（无 `resolve`，文档 eager 生成） |
| 映射 | `assets/groovyscript/mappings.srg`（5.4 MB，SRG→MCP，11 915 FD + 20 817 MD）常驻 4 张 `HashMap` |
| reload | `/gs reload` 重新执行 `ExpansionHelper.mixinClass/mixinConstProperty`、`ObjectMapperManager.registerObjectMapper` |

### 实测基线（本机，253 mod / 65 150 类 / 328 724 成员）

| 指标 | 数值 |
|---|---|
| `ClassGraph.scan()`（含 method/field 元数据） | **2.21 s**，常驻堆 ≈ **220 MB** |
| `ScanResult.getAllClasses()` 每次调用 | **42–56 ms**（每次重建并排序） |
| `ScanResult.getPackageInfo()` | 0.7–2.2 ms（有缓存） |
| Groovy 编译到 `CANONICALIZATION` | 274 行 **13 ms** / 768 行 **22 ms** / 1908 行 **44 ms**（中位数） |

> 结论：语义分析不是瓶颈，**索引介质与驻留策略**才是。

---

## 2. 平台迁移

### 2.1 Groovy 6 的事实

- GA **2026-09-22**，要求 **JDK 17+**，官方声明支持到 **JDK 25**。
- 性能相关（release notes）：
  - **Scoped `invokedynamic` invalidation**（GROOVY-12191 / 12259）：按 Class 的 `SwitchPoint` domain 失效，取代全局失效。
  - 更少分配、更少生成字节码；`switch` 表达式编成一等 AST（不再 desugar 成闭包）。
  - lexer/parser 内部重写（数值字面量、ASCII 标识符 DFA）。
  - GROOVY-11935（立即设置 call site target 以便更早 JIT 内联）、GROOVY-11905（非捕获 lambda）。
- 相关类：`org.apache.groovy.runtime.indy.IndyInvalidation` / `SwitchPointInvalidator`。

### 2.2 构建变更清单

- [ ] 删除 `jabel-javac-plugin`、其 `annotationProcessor` 引用与"jdk.unsupported shim"
- [ ] `options.release = 25`（或 21，见开放问题 Q1）；删除 `modernJava` toolchain hack
- [ ] `groovy_version = 6.0.x`
- [ ] 发布元数据 `javaVersions` 改为 25
- [ ] javadoc 的 `-tag reason:a:Reason:` 保留（Mixin 要求 `@reason`）

### 2.3 JDK 25 注意事项

| 项 | 影响 | 处理 |
|---|---|---|
| SecurityManager 已移除（JEP 486, JDK 24） | `AccessController` / `System.getSecurityManager` 相关逻辑失效 | 清理；`GroovyCodeFactory` 的 `PrivilegedAction` 包一层可直接内联 |
| `sun.misc.Unsafe` 内存访问废弃/告警 | `java-8-unsupported-shim` 在 25 上是负担 | 随 Jabel 一起删 |
| 强封装 | `AsmDecompileHelper` 反射 Groovy 私有内部类仍可行（unnamed module），但属脆弱依赖 | 见 4.2：改为从索引合成 `ClassNode` 后可整块删除 |
| 类文件版本 69 | Mixin/ASM 需支持 | Outlands 用 ASM 9.11.1，OK |

### 2.4 兼容性策略

`api` 包（`com.cleanroommc.groovyscript.api`）是下游 mod 的编译面。Java 8 → 25 是**断裂性变更**：

- 新分支产出独立 artifact（例如 `groovyscript-outlands` / `6.x` 版本线）；
- `master` 保持 4.0.30 + Java 8；
- 在 README / wiki 明确废弃路径与迁移说明。

---

## 3. 命名空间模型（贯穿全文）

| 层 | 类名 | 成员名 |
|---|---|---|
| MC jar（磁盘，未 patch） | Notch | Notch |
| install 后的 patched overlay | Notch（Phase 1 不变名） | Notch |
| mod jar（reobf 后） | 可读 | SRG |
| **运行期** | 可读（SRG 类名 == MCP 类名） | **SRG** |
| 脚本方言 | 可读 | MCP |

三条硬规则：

1. **SRG 与 MCP 的类名相同**，两次映射只作用于成员名。
2. **SRG 是身份，MCP 是视图**（与 Outlands `MemberRef` 的 javadoc 一致："an MCP name is a view, not something an index record is allowed to hold"）。
3. **SRG→MCP 不是单射**（Outlands 实测：21 622 个 SRG 名各对应唯一 MCP 名，而 2 145 个 MCP 名覆盖多个 SRG 名）→ 成员键必须是 `(name, descriptor)`，反查必须 **owner-scoped**。

---

## 4. 派发层重设计

### 4.1 Groovy 6 对现有 9 个 mixin 的影响（已验证）

| Mixin | Groovy 6.0.0 状态 | 处理 |
|---|---|---|
| `ClassNodeResolverMixin`（`@Overwrite findDecompiled`） | **`findDecompiled` 已不存在**（`isFromAnotherClassLoader` / `tryAsScript` 仍在，解析路径改为直接 `AsmDecompiler.parseClass`） | **删除**，改用 4.2 的公共钩子 |
| `AsmDecompilerMixin`（毒丸，禁止原生路径） | 目标 `AsmDecompiler.parseClass(URL)` 仍在 | **删除**（有自定义 resolver 后无必要） |
| `MetaClassImplMixin.@Overwrite invokePropertyOrMissing` | 5 参 → **6 参**（首位新增 `Class<?> sender`） | 必须重写签名 |
| `Java8Mixin`（`@Overwrite configureClassNode`） | 类与方法仍在；`Java17 → Java16 → Java10 → Java9 → Java8` 未覆写它；但 `configureTypeParameters(TypeVariable[])` → **`(TypeVariable[], AnnotatedNode)`** | `@Shadow` 失配，需改；见 4.3 的替代路线 |
| `CompUnitClassGenMixin`（`CompilationUnit$2` + ordinal 4 + `LocalCapture`） | 匿名类由 `$1..$3` → `$1..$4`，字节码形状不保证 | **换实现**（ordinal/LocalCapture 不可维护） |
| `ResolveVisitorMixin`（`@Overwrite visitClass`） | `visitClass` / `transformVariableExpression` 均在 | 复核；倾向改为 resolver 层解决 |
| `ClosureMixin`（`Closure.call(Object[])`） | 在 | 保留 |
| `ModuleNodeMixin` / `ModuleNodeAccessor` | `ModuleNode(SourceUnit)`、`setPackage`、`imports` 均在 | 保留 |
| `MetaClassImplMixin` 其余注入（`<init>(Class, MetaMethod[])`、`invokeMethod(Class,Object,String,Object[],boolean,boolean)`、`invokeStaticMissingMethod(Class,String,Object[])`、`addProperties()`） | 均在 | 保留 |
| （非 mixin）`AsmDecompileHelper` 反射 `AsmDecompiler$DecompilingVisitor.result` | 字段仍在；6.0 给该 visitor 新增 `visitTypeAnnotation` | 建议随 4.2 一起删除 |

### 4.2 用公共钩子替掉 2 个 mixin

`CompilationUnit#setClassNodeResolver(ClassNodeResolver)` 在 4.x / 6.0 都是 **public**（已 `javap` 验证）：

```java
compilationUnit.setClassNodeResolver(new GroovyScriptClassNodeResolver(...));
```

收益：

- 删除 `ClassNodeResolverMixin` + `AsmDecompilerMixin`（毒丸）；
- 解析策略集中在一个类里，不再依赖 Groovy 内部方法名；
- **为 4.3 的"索引即解析源"提供落点**。

### 4.3 索引即解析源（[建议]，分两步）

索引里已有 `(srgName, descriptor, access, annotations)` 与泛型签名，可以**直接合成 `ClassNode`**：

```
索引记录 → ClassHelper.make(name) + addField/addMethod/addConstructor + AnnotationNode
        → 作为 ClassNodeResolver 的返回值
```

好处（连锁）：

- 删除 `AsmDecompileHelper`（含私有字段反射）、对 `groovyjarjarasm` 的直接依赖；
- 删除 `Java8Mixin`（不再逐类反射重映射，索引里就是 deobf/可读名）；
- 编译期解析与运行期派发共用同一份数据。

风险：`@CompileStatic`、泛型推断、`@Override` 校验依赖 `ClassNode` 保真度。

> 因此分两步：
> **M1** 索引只喂 LSP，编译仍走 decompiler；
> **M2** 编译也改走索引，用一批真实脚本做回归。

### 4.4 收缩到 1 个 MetaClass mixin

`MetaClassImpl` 的 `invokePropertyOrMissing` / `invokeMissingMethod` 是 `private`，子类无法覆写；`invokeMethod`、`getProperty` 是 public。

目标形态：

```
GrSMetaClassCreationHandle（已有）
  ├─ 黑名单类        → BlackListedMetaClass（已是纯实现类，无需 mixin）
  ├─ Class / Script / GroovyObject → 各自子类（已有），承载 bindings 回落
  └─ 其余            → MetaClassImpl
                        └─ 仅 1 个 @Overwrite：invokePropertyOrMissing（6 参版本）
                           负责：property→closure 语义、missing 包装
```

### 4.5 Mixin 契约测试（最高价值流程改动）

现状失败模式：`@Overwrite` 目标消失 → mixin 静默不生效或半死不活。加入启动自检 / CI 矩阵：

```java
assertReads("mods.vanilla.furnace");            // 属性派发（ExpandoMetaClass + Getter）
assertCalls("stack.setRarity(RARE)");           // 注入方法
assertClosureProperty("def f={..}; obj.f(1)");  // property→closure 分支
assertBlocked("Runtime.getRuntime()");          // 必须抛 SandboxSecurityException
assertSrg("stack.getItem()");                   // SRG→MCP 派发
assertSideOnlyImport();                         // 服务端 import client-only 类不报错
```

这六条正好覆盖 4.1 表里的六类语义。

### 4.6 SRG 层保留

Outlands 生产环境仍是 SRG（`isDeobfuscatedEnvironment()` 由 `GradleStart.srg.srg-mcp` / `devExtraPath()` 判定，`FMLDeobfuscatingRemapper` 仍在）。

- **不能删** `GroovyDeobfMapper` 与 `GroovyCodeFactory` 的 `CachedClass` 注入；
- 但可以把它们从"运行期热路径"降级为"索引生成器的输入"（见 5.5）。

---

## 5. Outlands 集成

### 5.1 install 步骤与 patch 落盘（已核对 Foundation 文档）

- 产出 **overlay**：`<libraries>/top/outlands/outlands/<loaderVersion>/outlands-<v>-mc-client-patched.jar`
  - 只含被 patch 改写的类（1 170 / 7 957，2.8 MB），其余类仍来自 vanilla jar；
  - marker（`.cache`）：`side`、`loader.version`、`loader.pack.crc`、`input.entries/agg`、`output.entries/agg`、`output.size`。
- 合并视图 = `vanilla jar → overlay 覆盖 → mods/*.jar`。
  - 注意 `existsAtTarget=false` 的 22 个类（被补丁删除）在合并视图里**不能出现**。
- Loader 侧入口：`outlands.patchedJar`（`ClassPatchManager.prepatchedJar()`），缺失时回落运行期 binary patch。
- **Phase 2（SRG 变体）尚未落地**：文档写明 "Phase 1 must land first and **change no class bytes**"，Phase 2 才让 applier 输出 SRG 并由 loader 跳过 deobf（预计省 250–350 ms/launch，且是 AppCDS 前置）。

> **时序建议**：把 Phase 2 排在索引之前。落地后索引端**完全不需要 Notch→SRG**，`Java8Mixin` 整块可删。若先做索引，则只做 SRG→MCP 那一半，Notch→SRG 先借 loader 的 remapper。

### 5.2 索引产物（已具备）

| 组件 | 内容 |
|---|---|
| `ClassScanRecord` | 类头：`internalName`、`classVersion`、`superName`、`access`、`interfaces[]`、`annotations[]{name, member, values}` |
| `MemberRecord` + `MemberFile` | 每类全部成员：`name`、`descriptor`、`access`、`method`；`key()` = `name+descriptor`（方法）/ `name`（字段）；**按需读** |
| `ClassDetail` + `MemberDetail` + `DetailFile` | 泛型签名、checked exceptions、常量值、inner/enclosing、sourceFile |
| `ClassIndex` | 归档内按名排序 + 二分 + 包区间查询；**超类链只在归档内解析** |
| `JarAtRules` / `AtRule` | 每个归档的 AT 规则（可见性） |
| `IndexManifest` | `manifest.json`：`keys.chunks`（format + mapping salt）、`keys.order`、`unknownFrom`、`sources[]{pos,path,kind,role,fingerprint,classEntries,sections}`、`excluded[]{path,reason}`、`flags{dev,detail,registry,mcpNames}`；原子写 + `manifest.prev.json` 回退 + 异步 |
| `LoadIndex` | 查询门面（见 5.3） |
| `IndexExport` / `IndexDumper` | 下游 mod 的导出 API |

### 5.3 `LoadIndex` 可用 API（已核对）

```java
ClassScanRecord classInfo(String internalName);
MemberRecord[]  membersOf(String internalName);
ClassDetail     detailOf(String internalName);
List<ClassScanRecord> classesInPackage(String prefix);
List<File>      order();
List<String>    supertypes(String internalName);
boolean         isSameOrSubtypeOf(String type, String other);
Optional<String> srgToMcp(String owner, String name, String descriptor);
List<MemberRef>  mcpToSrg(String owner, String mcpName, @Nullable String descriptor);
Mappings         mappings();
AssetView        assets(); / vanillaAssets();
int              scan(String pathPrefix, boolean classesOnly, EntrySink sink);
```

`LoadIndex(File gameDir, List<File> order)` 为 **public 构造器** → 独立进程可复用同一套 cache 文件。

### 5.4 命名与映射

- `ClassNaming`：索引构建期应用一次（`identity()` 用于 deobf 安装）。
- `Mappings`（Outlands）：SRG→MCP 单张扁平表，`ABSENT / PENDING / READY`；**不打包 MCP 数据**（用户放表 / dev 读 `GradleStart.srg.srg-mcp` / 可选 `outlands.mappings.fetch`）。
- **GRS 现状与该设计的冲突**：GRS 打包了 5.4 MB `mappings.srg`。建议改为走 `Mappings`，`GroovyDeobfMapper` 在运行期只作为回退。
- **修掉现有盲区**：`GroovyDeobfMapper.getDeobfMethods(clazz) = DEOBF_METHODS.get(clazz.getName())`（按声明类精确匹配）+ `GroovyCodeFactory.shouldRemap()` 只认 `net.minecraft.` → mod 类里 override 的 MC 成员永远拿不到 MCP 名。改用 `srgToMcp(owner, …)` + 沿 `supertypes()` 走。

### 5.5 GRS 侧消费层

> 详细的 ClassGraph 移除、运行时补全导出、注册表缓存、图标导出与编辑器插件兼容方案见 [`classgraph-removal-lsp-plan.md`](./classgraph-removal-lsp-plan.md)。

引入窄接口，in-game 与独立进程共用：

```java
interface ClassSource {
    ClassScanRecord classInfo(String internalName);
    MemberRecord[]  membersOf(String internalName);
    ClassDetail     detailOf(String internalName);
    List<ClassScanRecord> classesInPackage(String prefix);
    List<String>    supertypes(String internalName);
    Optional<String> srgToMcp(String owner, String name, String descriptor);
}
// 实现 A：LoaderClassSource  → LoadIndex.active()
// 实现 B：FileClassSource    → manifest.json + section 文件（格式有 magic/rev/crc32c）
```

需替换的调用点（`ScanResult` 使用面只有 4 处）：

| 位置 | 现状 | 改法 |
|---|---|---|
| `CompletionProvider:269` | import 补全 `getAllClasses()` | `classesInPackage` / 前缀索引 |
| `CompletionProvider:668` | 类型补全 `getAllClasses()` | 同上 |
| `ClassGraphUtils` | 按 `ClassNode` 找 `ClassInfo` | `classInfo()` / `supertypes()` |
| `GroovyReflectionUtils` | `resolveMethodFromMethodInfo` | `membersOf()` + descriptor 匹配 |
| `JavaBeanException` | 逐成员 `loadClassAndGetMethod()` 定位坏成员 | 遍历 `membersOf()`，对 descriptor 里的类型名做 `Class.forName(name, false, loader)` |

### 5.6 还缺的两块（GRS 实现）

| Scope | 现状 | GRS 侧做法 |
|---|---|---|
| `IndexExport.Scope.REGISTRY` | `"Not implemented yet"`；manifest `flags.registry = false` | 用 `ObjectMapper` 遍历 `ForgeRegistries`（item/block/fluid），写成同格式 section；完成后 `flags.registry = true` |
| `IndexExport.Scope.NAMES` | `"Not implemented yet"`；`flags.mcpNames = false` | 把 `mappings.srg` 换成用户表 / 构建期生成（见 5.4） |

触发点：`/gs index`（新命令）或 `/gs runLS` 前 `dump(EnumSet.of(DETAIL, REGISTRY))`；异步、幂等、只报 `Report.error()`。

### 5.7 指纹

复用 install marker，不另造一套：

```
indexKey = output.agg + input.agg + loader.version + side + modsAgg + gsVersion (+ mcpMappingHash)
```

同一套判定同时覆盖 `outlands.install=off`、dev 运行（vanilla jar 不在 classpath）、overlay 缺失、手改实例。

### 5.8 已知限制 / 注意

1. `Mappings` 可能 `ABSENT` → 补全 label 回退到 SRG 名；`warnMissingOnce()` 已限制日志噪音。
2. `MemberFile` 体量远大于 headers → **必须保持按需读**，不要退化成全驻留（这是相对 ClassGraph 的最大收益）。
3. `ClassIndex` 只在归档内解析超类链（javadoc 明示）→ 跨归档继承用 `LoadIndex.supertypes()`。
4. `manifest.json` 含 `jvm.classFileVersion` → 独立 LS 可据此拒绝错配的索引。
5. `unknownFrom` 非 null 时，超出该位置的答案视为 best-effort。
6. mixin / ASM 造成的成员增量可忽略（见 5.9）。

### 5.9 mixin/ASM delta 的处理（可选）

会漏的只有"第三方 mod 用 mixin 往 MC 类加的 public API"。**不要缓存 transformed bytes**（失效键过宽：loader 版本 × mixin 配置集与顺序 × mod 集 × side × class file version × JVM）。若要补，缓存**元数据增量**：

```
MixinEnvironment.appliedConfigs + 每个 mixin 类的声明成员
  → overlay: targetClass → { added members }
```

确定性、可 diff、失效键只有"mixin 配置集 + 顺序 + loader 版本"。

> 关于 transformed-class 缓存：另立课题。原则是 **cache metadata, not bytes**；`-Dmixin.debug.export` 是导出而非缓存。

---

## 6. LSP 重设计

### 6.1 目标形态

```
        ┌─ 索引产物（mmap，只读）──┐
jar 指纹 ┤  classes/members/detail  ├─→ 独立 LS 进程（默认，读 manifest + sections）
registry ┤  registry snapshot       │        └─ 补全 / hover / goto / rename / diagnostics
        └─ dispatch registry ──────┘
                                     └─→ 游戏内 LS（可选 live 增强）
                                              ├─ 真实 registry 内容（`item('…')`）
                                              ├─ 行内图标（OpenGL，只能在游戏内）
                                              └─ reload 后的实时派发信息
```

### 6.2 待办

- [ ] `ClassSource` 替换 `ScanResult`（5.5）
- [ ] 删除 ClassGraph 依赖，含 `ScriptModContainer` 的 URL 清理 hack 与 `shadowJar` 的 `META-INF/versions` 排除理由
- [ ] `CompletionOptions(true, …)` + `completionItem/resolve`：文档生成移出热路径
- [ ] `TextDocumentSyncKind.Incremental`（`FileContentsTracker.didChange` 已支持 range 拼接）
- [ ] 编译请求去重：`didChange` 带版本号，在途编译结果过期即丢弃
- [ ] debounce（150–250 ms）+ 单线程/单 unit 串行化（消除 `newCachedThreadPool` 下的并发编译竞态）
- [ ] `listen()`：先 `new ServerSocket` 再异步建索引（避免"连不上"）
- [ ] VS Code 客户端：4 s 首连延迟 + 扫描 10 个连续端口 + 指数退避重试（参考 ProbeJS `ProbeWebClient`）
- [ ] `textureDecoration`：改为"按解析后的对象 id 缓存"（而非整段表达式文本的 sha1）+ 节流 + 每批限量
- [ ] `didClose` 时从 `compilationUnitsByScript` 移除 unit（当前无 evict）

### 6.3 与派发层的关系

LSP 能回答"名字存在"，但不能回答"这个名字落到哪个实现"。后者需要 **dispatch registry**（GRS 自己产出的小文件，随 `/gs reload` 重写）：

```
ExpandoMetaClass 注入记录（ExpansionHelper.mixinClass / mixinConstProperty）
ObjectMapper 签名与默认值
GroovyPropertyContainer 属性树
sandbox bindings（含闭包）
黑名单（GroovySecurityManager）
```

体量为几百 KB 级，与 65k 类的索引分开存放。

---

## 7. 重载

### 7.1 机制（已验证）

Groovy 4.0.30：

```
ClassInfo.incVersion()
  → VMPlugin.invalidateCallSites()
  → Java8.invalidateCallSites()          // 字节码: invokestatic IndyInterface.invalidateSwitchPoints
  → IndyInterface.invalidateSwitchPoints()   // 换掉唯一的 static SwitchPoint
  → JVM 内所有 indy 调用点一次性失效
```

且 4.0.30 **默认就编 indy**（实测：`foo.bar(1)` 产出 3 个 `invokedynamic`，bootstrap 为 `IndyInterface.bootstrap`）。

Groovy 6 改为 per-Class `SwitchPoint` domain（`IndyInvalidation`）→ reload 只影响被重新注册的类。

### 7.2 GRS 侧改动（不依赖版本升级）

- [ ] **幂等注册**：reload 时先判断 `MetaMethod`/`Getter`/`Setter` 是否已等价存在
- [ ] **批量提交**：一轮 reload 的所有 `ExpandoMetaClass` 变更攒到最后统一刷新
- [ ] **容器复用**：容器实例变化时只换 getter 背后的 supplier，不重新 `registerBeanProperty`
- [ ] **指标**：`/gs bench reload --n 20`（reload 耗时 + reload 后首次脚本调用耗时）作为回归门槛
- [ ] 用 `-Dgroovy.target.indy=false` 做对照实验，确认 indy 失效的占比

---

## 8. 脚本级 mixin 支持（研究结论）

### 8.1 参照：ZenUtils 的机制（已核对源码）

| 步骤 | 实现 |
|---|---|
| 早期注册 | `MixinInit implements IMixinConnector`（manifest 声明）→ `connect()` 里 `Mixins.addConfiguration("mixins.zenutils.*.json")`；把 CraftTweaker jar `addURL` 进 `Launch.classLoader` + `CoreModManager.getReparseableCoremods()` |
| 动态列表 | `mixins.zenutils.custom.json` 预设 `"mixins": []` + `plugin: CustomMixinPlugin`；`CustomMixinPlugin.getMixins()` 返回**可变静态列表**，脚本解析后 `addMixinClass(name)` 填入 |
| 语法入口 | preprocessor（CT 的 `IPreprocessor`）：`#loader mixin`、`#sideonly client`、`#mixin Inject {method: "...", at: {value: "HEAD"}}` |
| 注解生成 | `MixinAnnotationTranslator` 用 **ASM `AnnotationVisitor`** 直接写注解节点，覆盖 `@Mixin/@Shadow/@Inject/@At/@WrapOperation/@Local/@Share/…`，并强制 `remap = false` |
| 生成路径 | `MixinMethodOutput` / `MixinParsedZenClassMethod` / `MixinParsedClassConstructor` 插在类生成路径；`ExpressionMixinThis` 实现 `this0`；`MixinClassNameGen` 负责稳定类名 |
| 错误处理 | `CustomMixinErrorHandler` |

> 关键点：**不是"让语言支持注解"，而是"在编译器里塞注解生成器 + 一个可变 mixin 列表"**。

### 8.2 Groovy 的可行性与差异

更容易的部分：

- AST 注解就是最终字节码注解（`AnnotationNode` → `AsmClassGenerator` 原样写出），**无需 patch 输出层**；
- `@CompileStatic` 使 handler 方法体接近 javac 形态；
- `CompilationUnit.getClasses()` 提供字节码后处理点；
- 已有 `Preprocessor` 与 `CompilationCustomizer` 基建。

更难的部分：

| 坑 | 后果 | 处理 |
|---|---|---|
| `this` 语义 | 动态模式 `this` 是 `Script`/闭包 → 注入后炸 | 强制 `@CompileStatic`；`(this as Target)` → `ALOAD 0 + CHECKCAST`（等价 `this0`） |
| 闭包 | 生成内部类，target 里不存在 | 生成期拒绝（fail-loud） |
| 字段 = property | Groovy 自动加 getter/setter，`@Shadow` 要求裸字段 | 直接构造 `FieldNode`（`ACC_PRIVATE`） |
| 默认参数 / 可变参 / GString | descriptor 不符 | 生成前校验并拒绝 |
| 装箱 | `int` vs `Integer` | 按 target descriptor 强制类型 |
| SRG | 无 refmap → `remap=false`，方法体成员引用也须 SRG | 作者写 SRG，或生成后 `ClassRemapper` 做 MCP→SRG |
| class file version | 编在 JDK 25 → version 69 | 独立 `CompilerConfiguration`，`targetBytecode = "8"`（52） |
| 类可见性 | Mixin 只在 `LaunchClassLoader.findClass` 上生效 | 写 `cache/gsmixins/<hash>/*.class` → `addURL` → `CoreModManager.getReparseableCoremods()` |
| 加载顺序 | 只能处理**未加载**的类；脚本在 preInit/postInit 才解析 | mixin 脚本独立 load stage，**只跑一次、不参与 reload** |

### 8.3 最小可行实现（5 步）

1. 新增 load stage `mixin`（一次性，`#no_reload` 语义），收集 mixin 类清单；
2. 二次编译：把 mixin 脚本类重建为 `ClassNode`（显式 `FieldNode`/`MethodNode` + 强制 `CompileStatic`），在**独立 `CompilationUnit`** 中生成；
3. 注解生成器（Groovy 版 `MixinAnnotationTranslator`）：

```java
var ann = new AnnotationNode(Type.getDescriptor(Inject.class));
ann.visit("method", "func_70071_h");
var at = ann.visitAnnotation("at", Type.getDescriptor(At.class)); // @At[] 的单元素
at.visit("value", "HEAD");
at.visitEnd();
ann.visitEnd();
methodNode.addAnnotation(ann);
```

4. 校验器：闭包 / 默认参数 / GString / 非静态 handler / descriptor 不符 / 目标类不存在 → 直接拒绝；
5. 落盘 + `addURL` + 注册到 `IMixinConfigPlugin.getMixins()`（预声明空 config + 可变列表）。

### 8.4 能力边界对比

| 方案 | 能力 | 可 reload | 成本 |
|---|---|---|---|
| `ExpandoMetaClass`（已有） | 加/改 Groovy 侧可见的方法与属性 | ✅ | 已实现 |
| `Instrumentation.retransformClasses` | **只改方法体**（不能加成员/字段/父类） | ✅（重新 retransform） | 中 |
| 脚本 mixin | 完整 Mixin 能力（加成员、改签名、`@Overwrite`） | ❌ | 高（代码生成 + 校验 + 顺序） |

**建议**：把需求拆开 —— "改某个 MC 方法的行为"走 `retransform`（可 reload，覆盖大部分诉求），只有"给 MC 类加 API/字段"才用脚本 mixin，并且文档明确其启动期、不可 reload 的边界。

---

## 9. 里程碑

| 里程碑 | 内容 | 验收 |
|---|---|---|
| **M0 spike** | Outlands + Java 25 + Groovy 6；删 Jabel/shim；跑通 hello / `item()` / `mods.x.addRecipe` | 3 个脚本可编译可执行；记录 startup / dispatch / reload 基线 |
| **M1 派发层** | 自定义 `ClassNodeResolver`（删 2 个 mixin）；`invokePropertyOrMissing` 收成唯一 `@Overwrite`；6 项契约测试 | 契约测试全绿；mixin 9 → 3 |
| **M2 索引** | `ClassSource` 接 `LoadIndex`；删除 ClassGraph（含 `JavaBeanException`）；评估删除 `Java8Mixin` / `AsmDecompileHelper` | 游戏常驻 −200 MB；索引构建 ≤ 2 s（缓存命中 ≤ 50 ms） |
| **M3 LSP** | 独立进程 LS + `Incremental` + `resolve` + 前缀索引；live 模式保留 registry/图标/派发 | 补全 P95 ≤ 100 ms；游戏内模式可完全关闭 |
| **M4 重载** | 幂等 + 批量 + bench | reload 后首次脚本调用耗时不回退 |
| **M5（可选）脚本 mixin** | 第 8.3 节 5 步 + `retransform` 通道 | 启动期 mixin 可用；文档标注边界 |

---

## 10. 风险登记

| # | 风险 | 影响 | 缓解 |
|---|---|---|---|
| 1 | Groovy 6 内部重构导致 mixin 再次失效 | 派发层静默降级 | 4.5 契约测试进 CI；`@reason` 必填 |
| 2 | `@CompileStatic` / 泛型保真度不足以支撑"索引即解析源" | 脚本编译结果与运行期不一致 | 分两步落地（M1/M2），用真实脚本回归 |
| 3 | Foundation Phase 2 未落地 | 索引仍需 Notch→SRG | 先只做 SRG→MCP；Phase 2 后删除该跳 |
| 4 | `mappings.srg` 版本漂移（stable/39 vs Outlands `mcp_version`） | 补全给出运行期不存在的名字 | 构建期从同一份 mapping 生成 + 指纹锁 |
| 5 | `Mappings` 为 `ABSENT` | 补全标签退化为 SRG 名 | 明确提示；dev 环境自动可用 |
| 6 | 索引全量常驻（重蹈 ClassGraph 覆辙） | 内存回退 | 强制走 `LoadIndex` 的按需读；评审时以 RSS 为门槛 |
| 7 | 脚本 mixin 命中已加载类 | 静默无效 | 启动期 fail-loud + 文档边界 |
| 8 | `api` 包 Java 8 → 25 断裂 | 下游 compat 失效 | 独立版本线 + 废弃说明 |
| 9 | 并发重编译（`newCachedThreadPool` + 无同步） | 结果错位、线程抖动 | 单线程/单 unit 串行 + 版本号丢弃 |

---

## 附 A：验证方法（可复现）

```bash
# 1. 取两个版本的 groovy jar
curl -o g4.jar https://repo1.maven.org/maven2/org/apache/groovy/groovy/4.0.30/groovy-4.0.30.jar
curl -o g6.jar https://repo1.maven.org/maven2/org/apache/groovy/groovy/6.0.0/groovy-6.0.0.jar

# 2. 逐个核对 mixin 目标是否存在/签名是否变化
unzip -o -q g6.jar 'org/codehaus/groovy/control/*' 'groovy/lang/MetaClassImpl.class'
javap -p org/codehaus/groovy/control/ClassNodeResolver.class | grep -i decompiled      # 6.0 无 findDecompiled
javap -p groovy/lang/MetaClassImpl.class | grep -i invokePropertyOrMissing             # 5 参 → 6 参
javap -p org/codehaus/groovy/vmplugin/v8/Java8.class | grep -i configureTypeParameters # 参数数量变化
javap -p org/codehaus/groovy/control/CompilationUnit.class | grep -i resolver          # setClassNodeResolver 为 public

# 3. 匿名类编号
unzip -l g4.jar | grep -o 'CompilationUnit\$[0-9]*\.class' | sort
unzip -l g6.jar | grep -o 'CompilationUnit\$[0-9]*\.class' | sort

# 4. indy 与全局失效
javap -p -c org/codehaus/groovy/reflection/ClassInfo.class | grep -B25 invalidateCallSites
javap -p org/codehaus/groovy/vmplugin/v8/IndyInterface.class | grep -i switchpoint      # 4.0.30: 单个 static
unzip -l g6.jar | grep 'runtime/indy/'                                                  # 6.0: IndyInvalidation 等
```

实测脚本（ClassGraph 扫描 / `getAllClasses()` / Groovy 规范化编译耗时）尚未入库，建议后续放到 `tools/bench` 以便复现第 1 节的基线。

## 附 B：关键文件索引

| 主题 | 位置 |
|---|---|
| 派发层 mixin | `src/main/java/com/cleanroommc/groovyscript/core/mixin/groovy/` |
| mixin 配置 | `src/main/resources/mixin.groovyscript.json` |
| MetaClass 体系 | `src/main/java/com/cleanroommc/groovyscript/sandbox/meta/` |
| 类扩展注入 | `sandbox/expand/ExpansionHelper.java` |
| SRG 映射 | `sandbox/mapper/GroovyDeobfMapper.java`、`assets/groovyscript/mappings.srg` |
| CachedClass 钩子 | `sandbox/transformer/GroovyCodeFactory.java`、`core/visitors/` |
| 安全策略 | `sandbox/security/GroovySecurityManager.java` |
| LSP | `src/main/java/com/cleanroommc/groovyscript/server/`、`src/main/java/net/prominic/groovyls/` |
| VS Code 客户端 | `editors/vscode/src/main.ts` |
| Outlands 索引 | `<outlands>/src/main/java/net/minecraftforge/fml/common/discovery/{cache,index}/` |
| Outlands 扫描 | `<outlands>/.../discovery/ParallelJarParse.java` |
| Foundation 安装步骤 | `<foundation>/docs/install-step.md` |

## 附 C：开放问题

- **Q1** `release = 25` 还是 21？（25 才与目标运行时一致；21 更保守但放弃 JDK 25 的 GC/虚拟线程改进）
- **Q2** 是否把 `Scope.REGISTRY` 的实现回贡给 Outlands，而不是只在 GRS 里做？
- **Q3** 脚本 mixin 的语法入口：注解（语言原生）还是 `#mixin` 式 preprocessor（需要把 GRS 的 `Preprocessor` 从"文件级"升级为"语句级"）？
- **Q4** 是否保留一条 Java 8 兼容线（`master`）长期维护，还是彻底切换？
- **Q5** 独立进程 LS 的分发形态：随 mod 附带的可执行 jar，还是由编辑器扩展首次连接时从游戏下载？
