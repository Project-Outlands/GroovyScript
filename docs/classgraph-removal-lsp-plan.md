# ClassGraph 移除、LSP 数据导出与编辑器兼容计划

> 状态：Track A 已实施，自动构建与单元测试通过；dev + Neovim 手动 LSP 验证通过，production 与自定义 textureDecoration 验证延后
> 手动验证覆盖：类/成员/注册表补全、namespace 补全、hover、signature help、definition、references、rename、diagnostics、document/workspace symbols。Kate/KTextEditor 存在补全展示过滤问题，已确认不是 GRS 服务端问题。
> 范围：GRS 的 ClassGraph 移除、Outlands `LoadIndex` 接入、运行时补全导出、注册表缓存、物品图标导出、独立 LSP 与编辑器插件兼容
> 关联文档：`docs/java25-groovy6-outlands.md`

---

## 0. 结论先行

1. **ClassGraph 只服务于 LSP 和一次性的 `JavaBeanException` 诊断**，不参与 Groovy 脚本运行、编译或 mixin 派发。移除它不需要改脚本运行时。
2. **LSP 已经包含在模组 jar 中**：GRS 自己的 server 类、vendored 的 `net.prominic.groovyls`、Groovy、ClassGraph、lsp4j 都在 universal jar 或其 `META-INF/libraries` 中。
3. **LSP 只在客户端启动**，通过 TCP `25564` 提供服务；当前没有可独立运行的 `java -jar` LSP artifact。
4. **当前没有注册表导出或注册表缓存**。物品、方块、流体等补全全部在运行时直接读 `ForgeRegistries` / `FluidRegistry`。
5. **当前没有 Groovy 运行时模型导出**。bindings、ObjectMapper、ExpandoMetaClass、属性容器、脚本类、闭包、安全过滤全部在 LSP 进程中实时反射读取。
6. **当前图标是客户端 OpenGL 渲染后回读 PNG**，通过 `file:` URI 发给编辑器；它无法直接用于 headless/独立 LSP。
7. **推荐分两条 track**：
   - **Track A（近期，必须）**：保留游戏内 LSP，用 Outlands `LoadIndex` 替换 ClassGraph。协议不变，编辑器插件不需要 fork。
   - **Track B（后续，可选）**：导出类索引、注册表、运行时模型和图标，形成独立/混合 LSP。默认仍保持 TCP 和现有自定义请求，以兼容 IntelliJ 插件。
8. **物品图标可以部分绕过 OpenGL**：烘焙后满足保守条件的单 sprite 模型可直接导出 `TextureAtlasSprite` 像素；复杂模型仍在客户端渲染一次并导出 PNG。独立 LSP 只消费导出结果。

---

## 1. 当前实现事实

### 1.1 LSP 的打包与启动

当前构建产物 `build/libs/groovyscript-1.5.0.jar` 中：

- 包含 `com/cleanroommc/groovyscript/server/**`；
- 包含 vendored 的 `net/prominic/groovyls/**`；
- `META-INF/libraries/` 内嵌：
  - `groovy-6.0.1.jar`
  - `classgraph-4.8.165.jar`
  - `org.eclipse.lsp4j-0.20.1.jar`
  - `org.eclipse.lsp4j.jsonrpc-0.20.1.jar`
- `mcmod.info.jar.containedDeps` 声明了这些依赖。

本机样本：

| 项 | 大小/数量 |
|---|---|
| 模组 jar | 16.3 MiB |
| jar 内解压后总内容 | 55.07 MiB |
| 内嵌 libraries | 10.69 MiB |
| GRS server 类 | 14 个 class，约 0.06 MiB |
| vendored groovyls | 36 个 class，约 0.23 MiB |

启动点：

- `GroovyScript.onClientInit()`：读取 `-Dgroovyscript.run_ls=true`；
- `/grs runLS`：服务端发送 `StartLanguageServerPacket`，客户端执行 `GroovyScript.runLanguageServer()`；
- `GroovyScriptLanguageServerImpl.listen()`：
  1. 先构造 `GroovyScriptLanguageServerContext`；
  2. 在构造时执行完整 ClassGraph 扫描；
  3. 扫描完成后才 `new ServerSocket(25564)`；
  4. `accept()` 后为单个客户端创建 launcher，处理完后继续 accept。

这意味着：

- 专用服务端不会启动 LSP 线程；
- universal jar 仍然携带 LSP 代码和依赖；
- 客户端启动 LSP 时，端口直到 ClassGraph 扫描结束才可连接；
- 当前没有独立 LSP 进程入口。

### 1.2 ClassGraph 的全部使用点

| 文件 | 用途 | 替换方式 |
|---|---|---|
| `server/GroovyScriptLanguageServerContext.java` | 长期驻留的 `ScanResult`，扫描 class/method/field、系统 jar、mod classloader | `ClassSource`，游戏内接 `LoadIndex` |
| `net/prominic/groovyls/providers/CompletionProvider.java` | 包补全、类补全、静态星导入成员、方法/字段签名 | `ClassSource.packages()` / prefix / `membersOf()` |
| `net/prominic/groovyls/util/ClassGraphUtils.java` | 按 `ClassNode` 找允许的 `ClassInfo` | `ClassSource.classInfo()` + `supertypes()`；当前调用点为空，可删除 |
| `net/prominic/groovyls/compiler/util/GroovyReflectionUtils.java` | 把 `MethodInfo` 反射成 `Method` 以过滤不可用成员 | `MemberRecord` + descriptor 匹配；live 模式可保留反射校验 |
| `sandbox/JavaBeanException.java` | 一次性扫描某个类，逐个加载构造器/方法/字段找 side-only 坏成员 | `membersOf()` + descriptor 类型加载 |
| `sandbox/ScriptModContainer.java` | 从 `Launch.classLoader.getSources()` 删除 ClassGraph URL | 删除该 hack |
| `gradle/scripts/dependencies.gradle` | `contained('io.github.classgraph:classgraph:4.8.165')` | 删除依赖 |

### 1.3 当前 LSP 的运行时补全来源

以下数据**不在类索引里**，ClassGraph 无法提供：

1. `GroovyScriptSandbox.getBindings()`
   - `Mods`、`Log`、`EventManager`；
   - 全局 ObjectMapper；
   - 全局 binding 的别名。
2. `ObjectMapperManager`
   - 全局 mapper；
   - mod-scoped mapper；
   - mapper 冲突；
   - 签名、返回类型、文档、completer、texture binder、tooltip。
3. `ExpansionHelper` / `ExpandoMetaClass`
   - 注入到 `ItemStack`、`MetaClass`、`ModSupport` 等类的方法和属性；
   - `Hidden` 标记；
   - 方法文档。
4. `GroovyPropertyContainer`
   - `mods.<mod>.<registry>` 属性树；
   - registry 别名；
   - 全局 binding 与 mod property 的关系。
5. `CustomGroovyScriptEngine.getAllLoadedScriptClasses()`
   - 已加载 Groovy 脚本类；
   - 脚本公共方法、属性、内部类。
6. `GroovyScriptEarlyCompiler`
   - `import mods.<mod>.<registry>` 到局部变量的转换；
   - 默认 import customizer。
7. `GroovySecurityManager`
   - banned packages/classes/methods；
   - whitelist；
   - `@GroovyBlacklist`。
8. `DocumentationFactory` / `GroovyScriptDocumentationProvider`
   - GRS registry 方法文档；
   - 排序信息。
9. `GroovyDeobfMapper`
   - SRG → MCP 成员名视图。

因此，独立 LSP 不能只导出 ClassGraph 替代索引；还必须导出上述运行时模型。

### 1.4 当前注册表与缓存

当前注册表补全是纯 live 路径：

- `ItemStackMapper.provideCompletion()` → `ForgeRegistries.ITEMS.getKeys()`；
- `BlockStateMapper.provideCompletion()` → `ForgeRegistries.BLOCKS.getKeys()` + block properties；
- `ObjectMapper.Builder.completer(IForgeRegistry)` → 捕获 live registry；
- `Completer.ofNamed(...)` → 捕获 live supplier；
- `Completions.addAllOfRegistry()` → 每次请求实时枚举。

当前磁盘缓存只有：

- `<gameDir>/cache/groovy/_index.json`：编译脚本索引；
- `<gameDir>/cache/groovy/**`：编译 class 缓存；
- `<gameDir>/cache/groovy/texdecs/*.png`：图标缓存。

没有：

- `registry.json`；
- 注册表快照版本；
- 注册表指纹；
- 独立 LSP 可读的注册表 section；
- Outlands `IndexExport.Scope.REGISTRY` 实现；
- Outlands `IndexExport.Scope.NAMES` 实现。

Outlands 当前状态：

- `IndexDumper` 只实现 `DETAIL`；
- `REGISTRY` / `NAMES` 在 `Report.error()` 中明确返回 not implemented；
- `IndexManifest.flags.registry` / `flags.mcpNames` 硬编码为 `false`；
- manifest 位于 `<gameDir>/.outlands/cache/scan/manifest.json`。

### 1.5 当前物品图标管线

```text
AST 常量参数
  → ObjectMapper.invoke() 得到 ItemStack / FluidStack / IBlockState
  → TextureBinder 在 Minecraft 渲染线程绑定纹理
  → GL30 FBO + glReadPixels
  → 翻转 Y / ImageIO 写 PNG
  → cache/groovy/texdecs/<sha1>.png
  → LSP 返回 file: URI
  → VSCode / IntelliJ 读取本地 PNG
```

关键文件：

- `server/features/textureDecoration/TextureDecorationProvider.java`
- `server/features/textureDecoration/TextureDecoration.java`
- `mapper/TextureBinder.java`
- `mapper/TooltipEmbedding.java`
- `editors/vscode/src/features/TextureDecoration.ts`
- `editors/vscode/src/languageProviders/TextureDecorationLanguageProvider.ts`

当前问题：

1. 强依赖 Minecraft 客户端、渲染线程和 GL；
2. 直接使用 `GL30`，没有 `OpenGlHelper` / FBO 能力回落；
3. 未完整保存和恢复 GL 状态；
4. 未设置明确的透明 clear color；
5. 未检查 model manager / texture atlas 是否已烘焙；
6. 缓存键是 `sha1(mapperName + expressionText)`，不是解析后的对象身份；
7. `fileExists` 只判断文件存在，资源包或模型变化后可能信任旧图；
8. `textures` 静态 map 无清理上限；
9. tooltip embedding 会原地修改字符串；
10. 复杂图标无法在 headless LSP 中生成；
11. `file:` URI 要求编辑器与游戏在同一台机器、同一文件系统；
12. 独立 LSP 不能加载 `Minecraft` / LWJGL 类。

---

## 2. 目标架构

### 2.1 Track A：游戏内 LSP 去 ClassGraph

```text
Outlands LoadIndex
  ├─ classInfo / membersOf / detailOf / supertypes
  ├─ classesInPackage / prefix
  └─ mappings / assets
          ↓
     LoaderClassSource
          ↓
Groovy LS providers / CompletionProvider / GroovyASTUtils
          ↑
LiveGroovyScriptModel（sandbox / registries / ExpandoMetaClass）
```

特点：

- 不改变 LSP 协议；
- 不改变编辑器插件；
- 注册表、运行时补全、图标仍走 live 路径；
- 游戏启动后即可使用，不需要导表；
- 这是移除 ClassGraph 的最小闭环。

### 2.2 Track B：独立/混合 LSP

```text
游戏进程
  ├─ Outlands LoadIndex ───────────────┐
  ├─ Forge registries ────────────────┤
  ├─ Sandbox / ObjectMapper / EMC ─────┤→ LspDataExporter
  ├─ loaded script classes ───────────┤
  └─ baked models / icons ────────────┘
                                      ↓
                    .outlands/cache/grs/lsp/manifest.json
                                      ↓
独立 LSP 进程
  ├─ FileClassSource
  ├─ FileGroovyScriptModel
  ├─ RegistrySnapshot
  ├─ IconStore
  └─ TCP 25564 / stdio
                                      ↓
                              编辑器插件
```

推荐保留现有 TCP 协议作为默认传输：

- VSCode、IntelliJ、Emacs、coc.nvim 现有连接方式不变；
- 独立 LSP 可以绑定同一个 `25564`；
- `groovyScript/textureDecoration` 请求/响应结构不变；
- 独立 LSP 返回缓存 PNG 的 `file:` URI；
- 游戏内 live enhancer 可作为可选第二进程/第二端口，为动态数据提供增量更新。

如果改成 stdio：

- VSCode 源码在本仓库，可直接改；
- IntelliJ 插件在外部仓库，需要上游 PR 或 fork；
- Emacs/coc.nvim 只需改配置；
- Helix 等只支持 stdio 的客户端反而更简单。

### 2.3 与现有 M1/M2 的关系

`docs/java25-groovy6-outlands.md` 中：

- **M1**：索引只喂 LSP，编译仍走 decompiler；
- **M2**：编译也改走索引。

本计划：

- Track A 对应 **M1**；
- Track B 的类解析可以继续使用 M1 的索引；
- 但独立 LSP 若要完全脱离游戏 classloader，最终需要 M2 或等价的合成 `ClassNodeResolver`；
- 不建议把“删除 ClassGraph”和“重写 Groovy 编译解析”绑成同一个大改动。

### 2.4 能否直接在模组 jar 增加 `Main-Class`

**可以，但只能把它作为 bootstrap 入口，不能直接指向现有 `GroovyScriptLanguageServerImpl`。**

当前 manifest 没有 `Main-Class`，而且现有 LSP 入口依赖：

- `Launch.classLoader`；
- `GroovyScript.getSandbox()`；
- `GroovyScriptConfig` / `GroovyLog`；
- Minecraft / Forge registry 类型；
- `TextureDecorationProvider` 中的 Minecraft / LWJGL 类；
- Outlands `LoadIndex.active()`；
- 游戏初始化后才存在的 RuntimeModel。

因此，直接增加：

```text
Main-Class: com.cleanroommc.groovyscript.server.GroovyScriptLanguageServerImpl
```

只会得到 `NoClassDefFoundError` 或未初始化的 sandbox。并且 `java -jar` **不会自动把 `META-INF/libraries/*.jar` 加入 classpath**。

可行形态有三种；其中 **C 最适合当前 GRS 的发布方式**。

#### A. 模组 jar 内 bootstrap + nested LSP core jar

```text
groovyscript.jar
  META-INF/MANIFEST.MF
    Main-Class: com.cleanroommc.groovyscript.lsp.bootstrap.GrsLspBootstrap
  com/cleanroommc/groovyscript/lsp/bootstrap/GrsLspBootstrap.class
  META-INF/libraries/
    groovyscript-lsp-core-<version>.jar
    groovy-6.0.1.jar
    org.eclipse.lsp4j-0.20.1.jar
    org.eclipse.lsp4j.jsonrpc-0.20.1.jar
    gson / fastutil / asm / annotations / commons-*
```

bootstrap 只做与 Minecraft 无关的事情：

1. 从自己的 jar 读取 nested libraries；
2. 解压到 `.outlands/cache/grs/lsp/runtime/<version>/`；
3. 创建 `URLClassLoader`；
4. 设置 thread context classloader；
5. 反射调用 `groovyscript-lsp-core` 中的 standalone main；
6. 退出时关闭 classloader。

Forge 加载模组时会忽略 `Main-Class`，所以理论上可以做到同一个 jar 既是 mod 又是 `java -jar` 可执行文件。

#### B. 独立 fat jar

```text
groovyscript-lsp-<version>.jar
  Main-Class: com.cleanroommc.groovyscript.lsp.StandaloneMain
  Groovy / lsp4j / Gson / ASM / fastutil / GRS LSP core
```

优点：

- 模组 jar 保持当前 contained-deps 结构；
- 独立 jar 可以单独发布、签名和文档化；
- 不需要为 Forge 容器设计 nested-jar bootstrap；
- 更容易保证独立 jar 不引用 Minecraft 类。

如果产品需求必须是“只下载一个模组 jar”，选 A；否则可以优先选 B。

#### C. 游戏导出时顺便准备完整 standalone runtime（推荐）

游戏进程已经拥有：

- GRS 自己的 jar；
- `META-INF/libraries` 中的嵌套依赖；
- 当前 classpath 上的 Gson、ASM、fastutil 等库；
- 完整的版本信息和哈希。

因此可以在 `/grs exportLspData` 或首次导出时直接生成：

```text
.outlands/cache/grs/lsp/
  manifest.json
  runtime/
    groovyscript-lsp-core-<version>.jar
    lib/
      groovy-6.0.1.jar
      org.eclipse.lsp4j-<version>.jar
      org.eclipse.lsp4j.jsonrpc-<version>.jar
      gson-<version>.jar
      asm / fastutil / commons-*（按需）
    run-lsp.sh
    run-lsp.bat
    runtime.json
```

`runtime.json` 记录：

```json
{
  "javaVersion": 25,
  "mainClass": "com.cleanroommc.groovyscript.lsp.StandaloneMain",
  "classpath": [
    "groovyscript-lsp-core-1.0.0.jar",
    "lib/*"
  ],
  "manifest": "../manifest.json"
}
```

启动方式：

```text
./run-lsp.sh --transport tcp --port 25564
```

或：

```text
java -cp "groovyscript-lsp-core.jar:lib/*" com.cleanroommc.groovyscript.lsp.StandaloneMain
```

这种形态下：

- **模组 jar 不需要 `Main-Class`；**
- **不需要 Java bootstrap 类；**
- 游戏只做文件复制/解压，不做自定义 classloader；
- standalone core 在构建期产生为独立 jar，游戏导出时复制它；
- 依赖版本与游戏进程实际使用的版本一致；
- 可以用哈希跳过未变化文件；
- 编辑器直接启动导出目录中的 Java 进程。

注意：当前 LSP core 仍混在模组 jar 的类中，因此需要先在构建期产出 `groovyscript-lsp-core-<version>.jar`，然后作为模组资源或 nested library 随包携带。游戏运行时不需要从自己的 classloader 动态生成 jar。

如果希望用户连脚本都不用执行，可以让 core jar 自身带 `Main-Class`，并生成引用 `lib/*` 的 `Class-Path` manifest；但 Windows/路径含空格时，生成 `run-lsp.bat` / `run-lsp.sh` 更稳妥。

#### 三种方案共同的前置条件

无论 A、B 还是 C，standalone main 之前都必须先完成：

1. `ClassSource` 与 `FileClassSource`；
2. `GroovyRuntimeModel` 与文件实现；
3. 注册表/名字/图标导出；
4. `ILanguageServerContext` 去掉 `GroovyScriptSandbox`；
5. `CompletionProvider`、`GroovyASTUtils`、`DocumentationFactory` 去掉 GRS/Minecraft 直接依赖；
6. standalone `GroovyClassLoader` 替代 `Launch.classLoader`；
7. 客户端纹理代码拆出，headless 模式只返回导出图标；
8. 补齐 Gson、fastutil、ASM、annotations、commons-* 等当前由 Minecraft/Forge 提供的依赖。

standalone main 还应支持：

```text
--manifest <path>       # 默认从 workspace 向上查找 .outlands/cache/grs/lsp/manifest.json
--transport stdio|tcp
--port 25564
--workspace <path>
```

结论：**如果采用 C，模组 jar 完全不需要 `Main-Class` 或 bootstrap；游戏导出阶段直接准备完整 standalone runtime。真正需要先拆出的仍是无 Minecraft 依赖的 LSP core，并由游戏进程导出数据。**

### 2.5 缓存型独立 LSP 的最小运行依赖

如果 standalone LSP **只读取游戏进程导出的缓存**，它不需要模组的 `META-INF/libraries`，也不需要 Minecraft/Forge 运行库。

保留当前 Groovy 语言能力的最小依赖是：

| 依赖 | 用途 | 是否必需 |
|---|---|---|
| Java 25 | 运行 Groovy 6.0.1 与 LSP core | 必需 |
| Groovy 6.0.1 core jar | 解析/编译 Groovy 源文件到 AST，提供 scope、hover、signature help、diagnostics | 必需 |
| lsp4j + lsp4j-jsonrpc | LSP 协议与 JSON-RPC | 当前实现必需 |
| Gson | JSON-RPC 序列化、读取 manifest/JSONL 缓存 | 必需 |
| GRS LSP core | providers、AST visitor、缓存 reader、RuntimeModel | 必需 |
| 导出的 cache | 类索引、注册表、RuntimeModel、图标 | GRS 特性必需 |

明确**不需要**：

- Minecraft / Forge / Outlands loader 运行库；
- LaunchWrapper；
- LWJGL / OpenGL；
- ClassGraph；
- 模组中的 `strip-latest-forge-requirements`、`osxnarratorblocker` 等 contained deps；
- 游戏进程中的 live sandbox、registry、ExpandoMetaClass。

条件性依赖：

- 当前 GRS LSP 代码直接引用了 fastutil、commons-codec、ASM 等；如果完全不重构就启动 standalone，仍需打包这些通用库；
- 如果 cache reader 直接解析 `.class` 或泛型签名，需要 ASM；
- 如果缓存已经是 neutral 格式，standalone 运行期不需要 ASM；
- fastutil、commons-* 是当前 GRS 实现细节，可以打包，也可以在 LSP core 中用 JDK 集合/API 替换；
- JetBrains annotations 通常只需编译期。

Groovy 6.0.1 本身仍是必需的，因为当前 LSP 不是简单的“缓存查表”：它要解析用户正在编辑的 Groovy 源码。若连 Groovy 也去掉，就只能退化成静态补全/语法高亮服务，无法保留现有 hover、signature help、作用域分析和 diagnostics。

因此，缓存型 standalone LSP 的典型运行目录可以是：

```text
groovyscript-lsp/
  groovyscript-lsp-core.jar
  lib/
    groovy-6.0.1.jar
    org.eclipse.lsp4j-0.20.1.jar
    org.eclipse.lsp4j.jsonrpc-0.20.1.jar
    gson-2.10.1.jar
  cache/
    manifest.json
    runtime.json
    registry/*.jsonl
    icons/*.png
```

它不需要安装 Minecraft，也不需要模组 jar 中的那些内嵌库。

Gson 版本注意：

- GRS 当前没有直接声明 Gson 版本；
- `dependencies.gradle` 明确从 lsp4j 排除了 transitive Gson；
- 游戏内实际使用 Minecraft 1.12.2 自带的 **Gson 2.8.0**；
- lsp4j 0.20.1 声明的 Gson 范围是 **`[2.9.1, 2.11)`**；
- 因此 standalone LSP 建议单独使用 **2.10.1**，不要依赖游戏提供的 2.8.0；
- Outlands `projects/outlands/dependencies.gradle` 中的 `gson:2.15.0` 属于 installer 依赖，不是模组运行库。

lsp4j 版本注意：

- GRS 当前固定 **0.20.1**（2023 年发布），不是最新；
- 截至 2026-02，Maven Central 最新稳定版是 **1.0.0**，实现 LSP 3.18；
- **0.24.0** 是最后一个 0.x 版本，实现 LSP 3.17；
- lsp4j 1.0.0 的 Gson 范围放宽为 **`[2.9.1, 3.0)`**；
- 1.0.0 有 breaking API changes，升级应单独做兼容性验证；
- Track A 建议继续保留 0.20.1，避免把 ClassGraph 移除与协议库升级混在一起；
- Track B 的新 standalone core 可以优先评估 1.0.0；若 vendored Groovy LS 改动过多，可先用 0.24.0 作为保守升级。

---

## 3. `ClassSource` 设计

### 3.1 窄接口

```java
public interface ClassSource extends AutoCloseable {

    ClassHeader classInfo(String internalName);

    Member[] membersOf(String internalName);

    ClassDetail detailOf(String internalName);

    List<ClassHeader> classesInPackage(String packagePrefix);

    List<ClassHeader> classesWithPrefix(String internalPrefix);

    List<ClassHeader> classesBySimpleNamePrefix(String simpleNamePrefix);

    List<String> packages();

    List<String> supertypes(String internalName);

    Optional<String> srgToMcp(String owner, String name, String descriptor);

    List<MemberRef> mcpToSrg(String owner, String mcpName, @Nullable String descriptor);

    default boolean isSameOrSubtypeOf(String type, String other) {
        return type.equals(other) || supertypes(type).contains(other);
    }
}
```

建议 DTO 放在 GRS 自己的 `lsp-model` 模块，不直接暴露 Outlands 类型：

```java
public record ClassHeader(
        String internalName,
        int classVersion,
        @Nullable String superName,
        int access,
        String[] interfaces,
        Annotation[] annotations) {

    public record Annotation(String name, @Nullable String member, Map<String, Object> values) {}

    public String className() {
        return internalName.replace('/', '.');
    }
}

public record Member(
        String name,
        String descriptor,
        int access,
        boolean method) {
}

public record ClassDetail(
        @Nullable String signature,
        @Nullable Inner inner,
        @Nullable Enclosing enclosing,
        @Nullable String sourceFile,
        Map<String, MemberDetail> members) {
}
```

这样 `FileClassSource` 不需要加载 Outlands loader 或 Minecraft 类。

### 3.2 适配器

| 适配器 | 数据源 | 用途 |
|---|---|---|
| `LoaderClassSource` | `LoadIndex.active()` | 游戏内、生产 jar |
| `DirectoryClassSource` | dev classpath 目录 | 开发运行 |
| `JrtClassSource` | `jrt:/modules` | JDK 类 |
| `FileClassSource` | Outlands manifest + sections | 独立 LSP |
| `ScriptClassSource` | RuntimeModel 脚本类元数据 | Groovy 脚本类 |
| `CompositeClassSource` | 上述来源按优先级组合 | 统一查询 |

### 3.3 `LoaderClassSource`

职责：

- 将 Outlands `internalName` 转成 Groovy `ClassNode` 使用的点分名；
- 将 `ClassScanRecord` 转成 `ClassHeader`；
- 将 `MemberRecord` 转成 `Member`；
- 调用 `LoadIndex.supertypes()` 处理跨 jar 继承；
- 调用 `LoadIndex.srgToMcp()` / `mcpToSrg()` 做名字视图；
- 对 `ClassScanRecord.annotations` 应用 `GroovySecurityManager` 过滤；
- 不调用 `Class.forName`，不触发类加载。

安全过滤：

```java
boolean allowed(ClassHeader header) {
    String className = header.className();
    if (security.getWhiteListedClasses().contains(className)) return true;
    if (security.getBannedClasses().contains(className)) return false;
    if (!security.isValidPackage(className)) return false;
    for (Annotation annotation : header.annotations()) {
        // Outlands 的类注解 member 是类名；字段是字段名，方法是 name+descriptor。
        if (className.equals(annotation.member()) && isGroovyBlacklist(annotation.name())) return false;
    }
    return true;
}
```

成员过滤还要检查 `ClassScanRecord.Annotation.member()` 中的 `name + descriptor`，识别方法/字段上的 `@GroovyBlacklist`。

### 3.4 JRT 与目录

Outlands `LoadIndex` 当前主要面向 jar：

- `BorrowedArchive` 只接受 `JarFile`；
- `LoadIndex.scan()` 对目录调用 `JarFile` 会失败；
- `IndexManifest` 明确把 JDK 索引留给读取端；
- dev 目录没有稳定 fingerprint。

因此需要：

- `JrtClassSource`：遍历 `jrt:/modules`，用 ASM 读取类头/成员/detail；
- `DirectoryClassSource`：遍历 dev 目录 `.class`；
- 两者共用同一个纯类文件解析器。

建议让 Outlands 把 `VanillaIndex` 内部的类文件 visitor 提取为公共 `ClassFileIndexer`，避免 GRS 再写一份 ASM 解析器。

### 3.5 `FileClassSource`

读取顺序：

1. `manifest.json`；
2. 失败时读 `manifest.prev.json`；
3. 校验 `format`、`jvm.classFileVersion`、`keys.chunks`；
4. 按 `sources[].pos` 建立类路径顺序；
5. 按需读取 `headers` / `members` / `detail`；
6. 校验 section SHA-256 和文件内 CRC32C/fingerprint；
7. 保留 `unknownFrom`，之后的查询标为 best-effort。

内存策略：

- headers 可常驻；
- members/detail 按 archive 加载；
- 使用有字节上限的 LRU，避免把所有 fat jar 的成员表同时驻留；
- 不提供 `getAllMembers()`；
- prefix/simple-name 索引只存名字和 header 引用，不复制成员表。

### 3.6 调用点迁移

| 当前位置 | 新实现 |
|---|---|
| `CompletionProvider.getPackageInfo()` | `classSource.packages()` |
| `CompletionProvider.getAllClasses()` import 分支 | `classesWithPrefix()` |
| `CompletionProvider.getAllClasses()` 类型分支 | `classesBySimpleNamePrefix()` |
| 静态星导入 `info.getMethodInfo()` | `membersOf()` + `method/public/static` 过滤 |
| 静态星导入 `info.getFieldInfo()` | `membersOf()` + `field/public/static` 过滤 |
| `getDescriptor(MethodInfo)` | `getDescriptor(Member, ClassDetail)` |
| `classInfoToCompletionItemKind(ClassInfo)` | 根据 `access` 判断 interface/enum/class |
| `ClassGraphUtils` | `ClassSourceUtils` 或删除 |
| `GroovyReflectionUtils.resolveMethodFromMethodInfo()` | `MemberMatcher`，返回 boolean/MemberRef |
| `JavaBeanException` | `membersOf()` + descriptor 类型加载 |
| `ScriptModContainer` | 删除 URL 清理 hack |

### 3.7 Outlands 需要补的 API

建议按优先级：

1. `LoadIndex.classesWithPrefix(String internalPrefix)`；
2. `LoadIndex.packages()` 或 `ClassIndex.packages()`；
3. simple-name prefix 索引，或由 GRS 在导出期生成；
4. 目录 classpath 支持，或明确由 GRS `DirectoryClassSource` 负责；
5. 公共 `ClassFileIndexer`，供 JRT/目录复用；
6. `Mappings` 的导出/遍历 API；
7. `IndexExport.REGISTRY` / `NAMES` 实现；
8. manifest 的全局 sections 和 `flags` 更新；
9. `IndexDumper` 的单飞 scope 合并：当前第二个不同 scope 的请求会直接 join 正在运行的 dump；
10. `MemberFile` / `DetailFile` 的随机读取或分块格式，避免整 archive 读入。

---

## 4. Groovy 运行时模型导出

### 4.1 为什么不能只导出类索引

类索引只能回答：

- 有哪些 Java 类；
- 方法/字段签名；
- 继承关系；
- 泛型信息。

它不能回答：

- `item('…')` 是什么；
- `mods.vanilla.furnace` 是什么；
- `ItemStack` 被注入了哪些 GRS 方法；
- 哪些属性是 `Hidden`；
- 脚本里定义了哪些类和闭包；
- 哪些包/类被 sandbox 禁止。

这些必须由 `GroovyRuntimeModel` 导出。

### 4.2 注册点埋点

| 注册点 | 记录内容 |
|---|---|
| `GroovyScriptSandbox.registerBinding()` | name、aliases、类型、kind、文档 |
| `ObjectMapperManager.registerObjectMapper()` | mapper 元数据、scope、冲突 |
| `ExpansionHelper.mixinClass()` | target、方法、属性、hidden、文档 |
| `ExpansionHelper.mixinMethod()` | target、签名、static、文档 |
| `ExpansionHelper.mixinProperty()` / `mixinConstProperty()` | target、属性名、类型、读写性、hidden |
| `GroovyPropertyContainer.addProperty()` | mod id、registry aliases、属性树 |
| `CustomGroovyScriptEngine` 加载脚本类 | 类名、source URI、公共方法/属性/内部类 |
| `GroovyScriptEarlyCompiler` | 默认 imports、static stars、`mods.*` 树 |
| `GroovySecurityManager` | banned/whitelist 快照 |
| `GroovyScriptDocumentationProvider` | 预渲染 Markdown 文档 |

原则：**在注册时记录，而不是事后扫所有 ExpandoMetaClass**。事后扫描难以枚举动态类、闭包和已替换的 metaclass。

### 4.3 推荐 schema

拆成三个 section：

```text
runtime.json       # bindings、imports、mods、security、generation
mappers.jsonl      # ObjectMapper 签名、completer、文档、texture kind
expansions.jsonl   # Expando 方法/属性
scripts.jsonl      # 已加载脚本类
```

`runtime.json` 示例：

```json
{
  "format": 1,
  "generation": 42,
  "packId": "my_pack",
  "imports": [
    "net.minecraft.item.ItemStack",
    "net.minecraftforge.fml.relauncher.SideOnly"
  ],
  "staticStarImports": [
    "com.cleanroommc.groovyscript.helper.GroovyHelper",
    "net.minecraft.util.math.MathHelper"
  ],
  "bindings": [
    {
      "name": "Mods",
      "aliases": ["Mods", "mods"],
      "type": "com.cleanroommc.groovyscript.compat.mods.ModSupport",
      "kind": "object"
    },
    {
      "name": "item",
      "aliases": ["item"],
      "kind": "mapper",
      "mapper": "item"
    }
  ],
  "mods": [
    {
      "id": "vanilla",
      "aliases": ["vanilla", "minecraft"],
      "properties": [
        {
          "name": "furnace",
          "aliases": ["furnace"],
          "type": "com.cleanroommc.groovyscript.compat.vanilla.Furnace",
          "kind": "registry"
        }
      ]
    }
  ],
  "security": {
    "bannedPackages": ["java.io", "java.lang.reflect"],
    "bannedClasses": ["java.lang.Runtime"],
    "bannedMethods": {
      "java.lang.System": ["exit", "gc", "setSecurityManager"]
    },
    "whiteListedClasses": []
  }
}
```

`mappers.jsonl` 示例：

```json
{
  "name":"item",
  "scope":"global",
  "returnType":"net.minecraft.item.ItemStack",
  "signatures":[["java.lang.String","int"]],
  "documentation":"returns a item stack",
  "completer":{"kind":"registry","registry":"items"},
  "texture":{"kind":"item"},
  "tooltip":{"kind":"live"}
}
```

### 4.4 `Completer` 必须可描述

当前 `Completer` 是任意 lambda，无法序列化。建议改成 sealed interface：

```java
public sealed interface Completer permits
        RegistryCompleter,
        ValuesCompleter,
        CustomCompleter {
}
```

- `RegistryCompleter`：导出 registry 名和参数位置；
- `ValuesCompleter`：导出静态值列表；
- `CustomCompleter`：标记 `live-only`，独立 LSP 只保留签名和文档，不提供值补全。

兼容下游 mod：

- 旧 builder lambda 包装为 `CustomCompleter`；
- 导出时调用一次 `describe()`；
- 无法描述时静默降级，不破坏注册。

### 4.5 `ILanguageServerContext` 解耦

当前接口直接依赖：

```java
GroovyScriptSandbox getSandbox();
ScanResult getScanResult();
```

改成：

```java
public interface ILanguageServerContext {

    ClassSource getClassSource();

    GroovyScriptModel getRuntimeModel();

    FileContentsTracker getFileContentsTracker();

    DocumentationFactory getDocumentationFactory();
}
```

实现：

- `LiveLanguageServerContext`：包装 sandbox、registries、ExpandoMetaClass；
- `FileLanguageServerContext`：读取导出的 RuntimeModel。

### 4.6 `GroovyASTUtils` 的离线化

需要改写的动态解析：

- `resolveDynamicValue()`：live 模式返回真实对象；file 模式返回 `RuntimeValue` 描述；
- `fillClassNode()`：从 `ClassSource` 合成基础 `ClassNode`，再合并 RuntimeModel 的 expansions；
- `getMethodOverloadsFromCallExpression()`：优先使用导出的 mapper/closure 签名；
- `getMapperOfNode()`：查 RuntimeModel，不直接查 `ObjectMapperManager`；
- `getPropertyFromExpression()`：对 `mods.*` 使用导出的属性树；
- `methodNodeOfClosure()`：使用导出的 closure 参数类型；
- `DocumentationFactory`：使用预渲染文档和元数据 flag，不直接引用 `GroovyPropertyContainer` / `ModSupport`。

---

## 5. 注册表导出与缓存

### 5.1 当前 live 路径保留

Track A 不需要注册表导出，继续使用：

```java
items.addAllOfRegistry(ForgeRegistries.ITEMS);
```

Track B 才需要快照。快照必须覆盖：

- Forge registries；
- GRS reloadable/virtual registries；
- ObjectMapper 到 registry 的绑定；
- blockstate properties；
- fluid registry；
- 必要的显示名/tooltip 信息。

### 5.2 推荐目录

```text
.outlands/cache/grs/lsp/
  manifest.json
  manifest.prev.json
  runtime.json
  mappers.jsonl
  expansions.jsonl
  scripts.jsonl
  registry/
    items.jsonl
    blocks.jsonl
    blockstates.jsonl
    fluids.jsonl
    enchantments.jsonl
    potions.jsonl
    sounds.jsonl
    entities.jsonl
    biomes.jsonl
    professions.jsonl
  names/
    srg-to-mcp.tsrg
  icons/
    <key>.png
    <key>.json
```

Outlands 自身索引继续留在：

```text
.outlands/cache/scan/manifest.json
```

GRS manifest 引用 Outlands manifest 的 `keys.chunks` / `keys.order`，不复制类索引。

### 5.3 GRS manifest

```json
{
  "format": 1,
  "protocol": 1,
  "builtAt": "2026-01-01T00:00:00Z",
  "gameDir": "/path/to/minecraft",
  "packId": "my_pack",
  "side": "CLIENT",
  "generation": 42,
  "keys": {
    "classIndex": "sha256(outlands chunks + order)",
    "registry": "sha256(mods + registry revision + packmode)",
    "runtime": "sha256(grs version + script index + runConfig)",
    "icons": "sha256(registry + resource packs + model/texture crc)",
    "mcpNames": "sha256(mapping source + content)"
  },
  "outlandsManifest": "../scan/manifest.json",
  "sections": {
    "runtime": {"file":"runtime.json","size":1234,"sha256":"..."},
    "mappers": {"file":"mappers.jsonl","size":1234,"sha256":"..."},
    "registry/items": {"file":"registry/items.jsonl","count":5432,"sha256":"..."}
  },
  "flags": {
    "dev": false,
    "registry": true,
    "runtime": true,
    "icons": true,
    "mcpNames": true
  }
}
```

### 5.4 注册表 entry

```json
{"id":"minecraft:stone","class":"net.minecraft.block.Block","display":"Stone"}
{"id":"minecraft:log","class":"net.minecraft.block.Block","display":"Oak Log"}
```

blockstate properties 单独导出：

```json
{
  "block":"minecraft:log",
  "properties":{
    "axis":["x","y","z"],
    "variant":["oak","spruce","birch","jungle","acacia","dark_oak"]
  }
}
```

Mapper 绑定：

```json
{
  "mapper":"item",
  "registry":"items",
  "paramIndex":0,
  "includeMeta":true
}
```

### 5.5 触发时机

推荐触发点：

1. `LoaderState.AVAILABLE` 后：首次完整导出；
2. `/grs runLS`：确保导出的 manifest 存在且新鲜；
3. `/grs reload` / packmode 切换后：标记 dirty，脚本执行完成后异步导出；
4. resource pack 变化后：只刷新 icons；
5. 新增 `/grs exportLspData`：手动强制导出；
6. 可选 dev 配置 `groovyscript.lsp.export=true`：自动导出。

注意：当前 LSP 在 `FMLInitializationEvent` 启动，早于 `INIT` / `POST_INIT` 脚本。若此时导出，会漏掉后续脚本注册内容。因此：

- 游戏内 live LSP 不受影响；
- 文件导出必须在 `AVAILABLE` 或 reload 完成后进行；
- 启动时可以先开端口，再异步刷新数据版本。

### 5.6 失效键

```text
classIndexKey = outlands.keys.chunks + outlands.keys.order
registryKey  = sha256(mod set + registry event revision + packmode + grs generation)
runtimeKey   = sha256(grs version + sandbox generation + script cache index + runConfig hash)
iconKey      = sha256(registryKey + resource pack stack + model/texture CRC + renderer version)
namesKey     = sha256(mapping source + mapping content hash)
```

要求：

- 每个 section 独立失效；
- 未变化的 section 不重写；
- `manifest.json` 最后原子发布；
- 写失败保留上一代；
- reader 优先读新 manifest，失败时回退 `manifest.prev.json`；
- dev 目录要么禁用持久缓存，要么计算目录内容 hash。

### 5.7 Outlands `REGISTRY` / `NAMES`

建议分工：

- Outlands `REGISTRY`：导出通用 Forge registry keys，至少 item/block/fluid；
- GRS exporter：导出 mapper 绑定、blockstate properties、virtual registries、tooltip；
- Outlands `NAMES`：导出用户本地 mapping 表的 SRG→MCP 部分；
- GRS manifest：引用上述 section，并增加 runtime/icons。

MCP 数据许可策略：

- 不把 MCP 名字表打进独立 LSP artifact；
- 只写入用户本地缓存；
- 由用户放置 mapping 或从 dev mapping 生成；
- 独立 LSP 无 mapping 时回退 SRG 名并给出一次警告。

---

## 6. 物品图标导出与渲染绕过

### 6.1 推荐策略：客户端导出，任意端消费

```text
游戏客户端
  ├─ baked model / TextureAtlasSprite
  ├─ 简单模型 → 直接导出 sprite PNG
  └─ 复杂模型 → GL 渲染一次 → PNG
          ↓
   icons/<key>.png + icons/<key>.json
          ↓
独立 LSP 直接返回 file: URI
```

这样：

- GL 只发生在游戏客户端；
- 独立 LSP 不需要 LWJGL；
- 编辑器协议不变；
- 资源包变化时重新导出；
- 复杂图标不需要在 LSP 请求时渲染。

### 6.2 简单模型的保守判定

对某个 `(item, meta)` 的 `IBakedModel`，只有全部满足才走 sprite 直出：

- `!model.isBuiltInRenderer()`；
- `model.getQuads(...)` 四元组并集恰为一个 quad；
- 该 quad 的 sprite 等于 `model.getParticleTexture()`；
- sprite 为方形；
- quad 无 tint index；
- `!model.isGui3d()`；
- `!quad.shouldApplyDiffuseLighting()`；
- GUI transform 为单位变换；
- item 没有 `TileEntityItemStackRenderer`；
- 动画纹理只接受第 0 帧。

满足时可直接：

```java
int[][] pixels = sprite.getFrameTextureData(0);
BufferedImage image = toBufferedImage(pixels, sprite.getWidth(), sprite.getHeight());
ImageIO.write(image, "PNG", target);
```

这条路径不调用 OpenGL，也不依赖资源包层序，因为 sprite 已经是游戏实际烘焙/stitch 后的结果。

### 6.3 渲染验证

对每个模型分类做一次抽样验证：

```text
GL 渲染 16×16 → RGBA
sprite PNG 解码 → RGBA
maxChannelDelta <= 2/255 → kind=simple, verified=compare:2
否则 → kind=rendered，保存 GL 渲染 PNG
```

判定按模型做，不按每个物品做；数量级通常从数千物品降到数百模型。

### 6.4 导出数据

```json
{"id":"minecraft:stone","meta":0,"kind":"simple","sprite":"blocks/stone","verified":"compare:2"}
{"id":"minecraft:chest","meta":0,"kind":"rendered","icon":"icons/chest@0.png","iconSha256":"..."}
{"id":"minecraft:potion","meta":0,"kind":"dynamic"}
```

环境指纹：

```text
MC 版本 + registry generation + 模型/blockstate 资源 CRC
+ 资源包顺序 + GRS 版本 + renderer 版本
```

### 6.5 缓存键

不要再用表达式文本：

```text
item:<registryName>:<meta>:<nbtHash>
blockstate:<registryName>:<stateKey>
fluid:<registryName>:<nbtHash>
custom:<mapperName>:<stableId>
```

每个 key 写 sidecar：

```json
{
  "key":"item:minecraft:stone:0:none",
  "kind":"simple",
  "environment":"...",
  "sha256":"...",
  "width":16,
  "height":16
}
```

`fileExists` 不能单独作为缓存命中条件；必须校验 sidecar 的 environment 和 hash。

### 6.6 GL 路径加固

如果保留实时 GL renderer：

- 使用 `OpenGlHelper.isFramebufferEnabled()` 检测；
- 优先使用 Minecraft `Framebuffer` 封装，或至少做 FBO fallback；
- 设置 clear color 为 `(0,0,0,0)`；
- 保存/恢复 viewport、matrix mode、matrix stack、texture binding、FBO、depth/blend/alpha 状态；
- 检查 model manager / texture atlas ready；
- 每批限制 32–64 个图标；
- 请求 debounce 150–250 ms；
- 单个图标异常不失败整批；
- resource pack reload 时清理 `textures` map 和旧缓存；
- tooltip 返回新列表，不原地修改缓存字符串。

### 6.7 不能可靠绕过的部分

以下情况不要用模型 JSON 猜测：

- `builtin/*` / TESR；
- 箱子、潜影盒、旗帜、头颅、告示牌；
- 多层染色；
- `ItemMeshDefinition`；
- CTM / 自定义 `ICustomModelLoader`；
- 3D 方块和 GUI 旋转；
- 依赖 NBT、世界状态或时间的动态图标。

这些要么：

1. 客户端预先渲染并导出 PNG；
2. 保持 live-only；
3. 显示占位图或不显示图标。

---

## 7. 编辑器插件与 fork 矩阵

| 编辑器/插件 | 来源 | 当前连接方式 | 是否需要 fork |
|---|---|---|---|
| Visual Studio Code | 本仓库 `editors/vscode` | TCP socket + 自定义 `groovyScript/textureDecoration` | **不需要外部 fork**；协议/传输变化时直接改本仓库 |
| IntelliJ IDEA | `IntegerLimit/GroovyScriptPlugin` | LSP4IJ + TCP socket + 同一自定义请求 | TCP/schema 不变则**不需要**；改 stdio、自动启动或请求 schema 时需要上游 PR 或 fork |
| Emacs | 网站提供的 `lsp-groovyscript.el` | `lsp-mode` TCP | 不需要；只改配置/文档 |
| Vim/Neovim | `coc.nvim` 配置 | TCP | 不需要；只改配置 |
| Helix | 通用 LSP 客户端 | 视版本而定，通常偏 stdio | 不需要 fork；可能需要 stdio server 或 `socat` 桥 |
| Sublime Text | 通用 LSP 客户端 | stdio 常见 | 不需要 fork；需要独立 stdio server |
| GroovyLanguageServer | `GroovyLanguageServer/groovy-language-server` | 上游 stdio server | GRS 已 vendored 33–36 个类形成本地 fork；继续本地修改或拆成独立维护 fork |
| 其他通用 Groovy 扩展 | 各插件市场 | 可能启动自己的 Groovy LS | 不建议与 GRS 扩展同时启用，避免抢占 `.groovy` |

### 7.1 保持兼容的建议

默认保留：

- TCP `25564`；
- 现有 LSP 方法；
- `groovyScript/textureDecoration` 方法名；
- `TextureDecorationInformation { range, textureUri, tooltips }` 结构；
- `file:` URI；
- 现有 initialize experimental capability。

新增能力可以作为 experimental 可选字段：

```json
{
  "textureDecorationProvider": true,
  "runtimeGeneration": 42,
  "registryGeneration": 7,
  "dataStatusProvider": true
}
```

旧客户端会忽略未知字段。

### 7.2 IntelliJ 插件何时真的需要 fork

只有以下变化才需要：

- 从 TCP 改为 stdio；
- 改变 `groovyScript/textureDecoration` 请求/响应；
- 改变 icon URI 形式；
- 需要插件自动启动独立 LSP；
- 需要新的客户端能力协商。

如果独立 LSP 仍监听 TCP 且返回相同的 `file:` URI，则 IntelliJ 插件无需修改。

---

## 8. 实施阶段

### Phase 0：基线与差分测试

- 记录 ClassGraph 基线：扫描时间、RSS、包/类/成员数量；
- 为代表性 modpack 生成 golden 数据；
- 添加 `ClassSource` 接口；
- 可临时保留 test-only ClassGraph 做差分，最终测试产物也不应依赖它。

验收：

- 当前补全结果有可比较基线；
- 性能门槛明确。

### Phase 1：Track A 去 ClassGraph

- 实现 `LoaderClassSource`；
- 实现 `JrtClassSource`；
- 实现 `DirectoryClassSource`；
- 实现 `CompositeClassSource`；
- 迁移 `CompletionProvider`、`GroovyReflectionUtils`、`JavaBeanException`；
- 删除 `ClassGraphUtils`、`ScriptModContainer` hack、ClassGraph 依赖。

验收：

- 游戏内 LSP 不依赖 ClassGraph；
- jar 中不再有 ClassGraph；
- 补全、hover、signature help、静态星导入回归通过；
- RSS 明显下降，prefix 查询 p95 < 10 ms。

### Phase 2：RuntimeModel 埋点

- 在 bindings、ObjectMapper、ExpansionHelper、属性容器、脚本类加载处记录元数据；
- 增加 generation；
- 将 `Completer` 改为可描述接口；
- live LSP 改为通过 `GroovyScriptModel` 读取，而不是散落反射。

验收：

- live 补全结果与 Phase 1 一致；
- 可导出完整 RuntimeModel；
- 下游自定义 mapper 不能导出时优雅降级。

### Phase 3：注册表/名字导出

- 实现 GRS registry exporter；
- 实现 Outlands `REGISTRY` / `NAMES`，或先由 GRS 写同格式 section；
- 增加 `/grs exportLspData`；
- 在 `AVAILABLE`、reload、resource pack change 后刷新；
- 原子发布 GRS manifest。

验收：

- 导出的物品/方块/流体/blockstate 补全与 live 一致；
- reload 后 generation 增加；
- 旧 manifest 可回退；
- 无 MCP 数据时 SRG 回退正常。

### Phase 4：`FileClassSource` 与独立 LSP 核心

- 提取纯 index reader；
- 实现 `FileClassSource`；
- 实现 `FileGroovyScriptModel`；
- 去掉 `ILanguageServerContext` 对 sandbox 的依赖；
- 提取 `grs-lsp-core`，确保不 import `net.minecraft.*`；
- 增加 TCP/stdio 两种 transport。

验收：

- 独立进程可在无 Minecraft classpath 下启动；
- 同一 manifest 下补全结果与游戏内一致；
- 旧编辑器协议兼容。

### Phase 5：图标导出

- 实现 baked-model 简单判定；
- 实现 sprite PNG 直出；
- 复杂模型 GL 导出；
- 增加 sidecar、环境指纹、缓存清理；
- 独立 LSP 返回导出图标。

验收：

- 简单图标与 GL 渲染逐像素差 ≤ 2/255；
- 复杂图标使用导出 PNG；
- 资源包切换后旧图不命中；
- headless LSP 不加载 LWJGL。

### Phase 6：清理与文档

- 删除旧 ClassGraph 相关代码和依赖；
- 评估删除/迁移 `mappings.srg`；
- 更新 `editors/README.md` 和网站文档；
- 如有传输变化，向 IntelliJ 插件提交 PR；
- 决定游戏内 LSP 是保留为 live enhancer，还是改为可选组件。

---

## 9. 测试与验收指标

### 9.1 功能

- import 包补全；
- import 类补全；
- 类型 simple-name 补全；
- 成员补全；
- 静态星导入；
- 全局 bindings；
- ObjectMapper 签名和值补全；
- `mods.*` 属性树；
- Expando 方法/属性；
- 脚本类；
- 闭包 binding；
- 安全过滤；
- SRG→MCP 显示；
- 注册表 reload 后更新；
- 图标 simple/rendered/dynamic 三种路径。

### 9.2 索引正确性

- 第一个 classpath 档案胜出；
- 跨 jar 继承；
- 重复 mod id；
- jar 无 record 时返回 miss；
- `unknownFrom` 后标 best-effort；
- CRC/fingerprint 错误时拒绝缓存；
- manifest 损坏时回退上一代；
- JRT 与目录源补齐。

### 9.3 性能

参考基线：

- ClassGraph 扫描约 2.21 s；
- 常驻堆约 220 MB；
- `getAllClasses()` 每次 42–56 ms。

目标：

- 索引构建 ≤ 2 s；
- 缓存命中 ≤ 50 ms；
- prefix 查询 p95 < 10 ms；
- 成员冷查询 < 2 ms/archive；
- 不把所有 archive 的成员表同时驻留；
- 去 ClassGraph 后 RSS 至少下降一个数量级中的显著部分，以实测为准。

### 9.4 打包

- `groovyscript.jar` 中无 `io/github/classgraph`；
- 无 `META-INF/libraries/classgraph-*.jar`；
- 专用服务端不启动 LSP；
- 独立 LSP artifact 不含 Minecraft/Forge 运行时依赖；
- 所有 vendored 代码保留许可证声明。

---

## 10. 风险与非目标

### 10.1 风险

| 风险 | 处理 |
|---|---|
| Outlands 索引不含 mixin 追加成员 | 与 ClassGraph raw scan 一致；编译路径继续走 transformer，不把索引当 transformed view |
| dev 目录无指纹 | `DirectoryClassSource` 实时读，或禁用持久缓存 |
| JDK 类缺失 | 必须实现 `JrtClassSource` |
| `MemberFile` 整 archive 读入 | LRU + 字节上限；后续加分块/offset table |
| 自定义 Completer 不可导出 | `CustomCompleter` 标记 live-only，独立 LSP 降级 |
| 自定义 TextureBinder 不可导出 | live-only 或占位图 |
| MCP 许可 | 只写用户缓存，不随 artifact 分发 |
| 协议变化导致 IntelliJ 不兼容 | 默认保持 TCP + 现有 schema |
| 图标缓存信任旧文件 | sidecar + environment + hash |
| GL 状态污染游戏 | 完整保存/恢复，批量限制，异常隔离 |

### 10.2 非目标

- 不重写 Minecraft 渲染器；
- 不用模型 JSON 猜复杂图标；
- 不让独立 LSP 执行脚本；
- 不让 `ClassSource` 触发类加载；
- 不在第一阶段重写 Groovy 编译解析；
- 不强制所有编辑器迁移到 stdio；
- 不删除旧注解或旧 mod 兼容路径。

---

## 11. 推荐的第一个 PR

建议第一个 PR 只做 Track A：

1. 新增 `ClassSource`、`LoaderClassSource`、`JrtClassSource`、`DirectoryClassSource`、`CompositeClassSource`；
2. 迁移 `CompletionProvider` / `GroovyReflectionUtils` / `JavaBeanException`；
3. 删除 `ClassGraphUtils`、`ScriptModContainer` hack、ClassGraph 依赖；
4. 增加 golden/差分测试和性能基准；
5. 不改 LSP 协议，不改编辑器插件，不做独立进程。

这一步即可：

- 消除 220 MB 级 ClassGraph 常驻索引；
- 移除 ClassGraph 启动扫描；
- 保留现有游戏内 LSP 的全部 live 能力；
- 为后续 RuntimeModel、注册表导出和独立 LSP 打下窄接口基础。

之后再做 RuntimeModel 和导出，避免把“移除 ClassGraph”与“独立 LSP”两个风险绑在一起。

---

## 12. 初步实施 TODO（Track A）

> 本节只规划游戏内 LSP 从 ClassGraph 切换到 Outlands `LoadIndex` 的第一步；不包含独立 LSP、注册表导出、RuntimeModel 导出和 lsp4j 升级。

### 12.1 实施路径

建议拆成三个可独立回滚的阶段：

1. **阶段 1：建立窄接口和适配器，不改变现有行为**
   - 新增 `ClassSource` / `ClassHeader` / `Member` / `ClassDetail` / `MemberRef`；
   - 新增 `LoaderClassSource`、`DirectoryClassSource`、`JrtClassSource`、`CompositeClassSource`；
   - 暂时保留 ClassGraph，仅用于差分测试和回退；
   - 适配器单元测试先通过。
2. **阶段 2：迁移调用点并删除 ClassGraph**
   - `ILanguageServerContext` 暴露 `ClassSource`；
   - 迁移 `CompletionProvider`、`GroovyReflectionUtils`、`JavaBeanException`；
   - 删除无调用的 `ClassGraphUtils`；
   - 删除 `ScriptModContainer` 的 ClassGraph URL 清理 hack；
   - 删除 ClassGraph contained 依赖。
3. **阶段 3：dev/production 验证和性能收尾**
   - 验证 dev 目录、生产 jar、JDK 三类来源；
   - 验证重复类、静态星导入、安全过滤和 `JavaBeanException`；
   - 记录启动时间、类/成员数量和常驻内存；
   - 更新文档并确认 jar 中不再含 ClassGraph。

### 12.2 TODO 清单

#### 阶段 1：接口与适配器

- [ ] 在 `net.prominic.groovyls.classindex` 新增窄接口和 DTO，不直接暴露 Outlands 类型。
- [ ] 为 `ClassSource` 定义包查询、FQCN prefix、simple-name prefix、成员、detail、supertypes 和映射查询。
- [ ] 实现 `LoaderClassSource`：
  - [ ] `LoadIndex.active()` 为空时给出明确错误；
  - [ ] `ClassScanRecord` / `MemberRecord` / `ClassDetail` 转 DTO；
  - [ ] 通过 `LoadIndex.order()` + `ClassIndex.all()` 构建去重后的类视图；
  - [ ] 通过 `ClassIndex.withPrefix()` 实现 FQCN prefix；
  - [ ] 包列表从类头派生，不依赖 Outlands 新 API；
  - [ ] simple-name prefix 在 GRS 侧建立轻量索引；
  - [ ] `supertypes()` / `isSameOrSubtypeOf()` 直接委托 `LoadIndex`；
  - [ ] 保留 SRG/MCP 查询接口，第一阶段不改变现有名字视图。
- [ ] 实现 `DirectoryClassSource`：
  - [ ] 枚举 dev classpath 目录下的 `.class`；
  - [ ] 按需用 ASM 读取类头和成员；
  - [ ] 不生成持久 fingerprint，首次实现允许实时读取。
- [ ] 实现 `JrtClassSource`：
  - [ ] 通过 `ModuleLayer.boot()` / `ModuleReader` 枚举 JDK 类；
  - [ ] 按需读取类头和成员，避免启动时 ASM 解析全部 JDK 类；
  - [ ] 覆盖 `java.lang`、`java.util`、`java.io` 等常见补全来源。
- [ ] 实现 `CompositeClassSource`：
  - [ ] 按 classpath 顺序组合 JRT、目录和 jar；
  - [ ] 同名类保留第一个来源；
  - [ ] 合并包和 prefix 结果并去重；
  - [ ] 对未覆盖来源返回空而不是抛异常。
- [ ] 实现 `FilteringClassSource` 或等价装饰器：
  - [ ] 复用 `GroovySecurityManager` 的 banned/whitelist 规则；
  - [ ] 过滤类、方法、字段上的 `@GroovyBlacklist`；
  - [ ] 保持当前 ClassGraph 的类级过滤行为。
- [ ] 添加 JUnit 5 测试依赖和首批适配器测试。

#### 阶段 2：调用点迁移

- [ ] `ILanguageServerContext` 用 `ClassSource getClassSource()` 替换 `ScanResult getScanResult()`。
- [ ] `GroovyScriptLanguageServerContext`：
  - [ ] 从 `LoadIndex.active()` 构建 `CompositeClassSource`；
  - [ ] 包装安全过滤；
  - [ ] 记录来源数量、类数量和初始化耗时；
  - [ ] 移除构造时的 ClassGraph 扫描。
- [ ] `CompletionProvider`：
  - [ ] import 包补全改用 `packages()`；
  - [ ] import 类补全改用 `classesWithPrefix()` / `classesBySimpleNamePrefix()`；
  - [ ] 普通类型补全改用 simple-name prefix；
  - [ ] 静态星导入改用 `membersOf()` + `ACC_PUBLIC | ACC_STATIC`；
  - [ ] 方法签名改用 `Member.descriptor()`，不再依赖 `MethodInfo`；
  - [ ] 类/接口/enum 种类改用 `ClassHeader.access()` 判断。
- [ ] `GroovyReflectionUtils`：
  - [ ] 用 `Member` + ASM `Type` 解析参数类型；
  - [ ] 通过 `Launch.classLoader` 做 live 反射校验；
  - [ ] 保持 banned method / `@GroovyBlacklist` 过滤。
- [ ] `JavaBeanException`：
  - [ ] 用 `ClassSource.membersOf()` 替代一次性 ClassGraph 扫描；
  - [ ] 用 descriptor 反射加载构造器、方法和字段；
  - [ ] 保持现有 side-only 自动配置输出格式。
- [ ] 删除 `ClassGraphUtils`。
- [ ] 删除 `ScriptModContainer` 中的 ClassGraph URL 清理代码。
- [ ] 删除 `gradle/scripts/dependencies.gradle` 中的 ClassGraph contained 依赖。

#### 阶段 3：验证与收尾

- [ ] 差分测试：
  - [ ] 同一批类在 ClassGraph 与 `LoaderClassSource` 下的类头、成员、包和 prefix 结果一致；
  - [ ] 重复类按 classpath 第一来源解析；
  - [ ] 静态星导入只返回 public static 成员；
  - [ ] 安全过滤结果与现状一致。
- [ ] dev 运行验证：
  - [ ] `runClient` 下 dev 目录类可补全；
  - [ ] JDK 类可补全；
  - [ ] mod jar 类可补全；
  - [ ] LSP 启动时 `LoadIndex.active()` 非空。
- [ ] production 运行验证：
  - [ ] 构建 universal jar 并检查无 `io/github/classgraph`；
  - [ ] 检查无 `META-INF/libraries/classgraph-*.jar`；
  - [ ] 实际启动游戏并连接编辑器验证补全。
- [ ] 性能记录：
  - [ ] ClassGraph 基线：扫描时间、类/成员数量、RSS；
  - [ ] Outlands 索引：LSP context 初始化时间、类/成员数量、RSS；
  - [ ] 确认不再有全 classpath 第二次扫描。
- [ ] 文档更新：
  - [ ] 更新 `docs/classgraph-removal-lsp-plan.md` 的状态；
  - [ ] 记录已知降级：detail 未导出时泛型签名可能只有 descriptor；
  - [ ] 记录未覆盖的 Outlands 索引来源和后续方案。

### 12.3 第一阶段明确不做

- 不实现 `FileClassSource`；
- 不导出 RuntimeModel、注册表、图标；
- 不实现独立 LSP 进程；
- 不升级 lsp4j；
- 不修改 LSP 协议和编辑器插件；
- 不重写 Groovy 编译解析；
- 不把 Outlands 索引当作 mixin/access transformer 后的 transformed view。

### 12.4 已确认的实施约束

1. `LoadIndex.active()` 在 mod discovery 后激活，GRS 客户端初始化启动 LSP 时通常已经可用。
2. `LoadIndex` 现有公开 API 足够实现第一阶段适配器，但缺少全局 `allClasses()` / prefix / package 便捷方法；GRS 可通过 `order()` + `indexOf()` + `ClassIndex.all()` 在本地构建视图。
3. `LoadIndex` 当前不为 dev 目录和 JDK JRT 提供类索引，必须由 `DirectoryClassSource` / `JrtClassSource` 补齐。
4. `detailOf()` 在 detail 文件不存在时会缓存 miss；`IndexDumper.dump(DETAIL)` 目前不会清除该 miss。因此第一阶段不能依赖“先查 detail、后台导出后自动恢复”的行为。要么仅使用 descriptor，要么先导出 detail 再查询，或后续修正 Outlands 的缓存失效。
5. `MemberRecord.descriptor()` 已包含参数和返回类型，足够恢复当前静态星导入补全所需的基本签名；泛型 signature 属于可选增强。

### 12.5 当前实施结果

已完成后：

- 新增 `net.prominic.groovyls.classindex`：
  - `ClassSource`、`ClassHeader`、`Member`、`MemberRef`、`ClassDetail`；
  - `AsmClassParser`；
  - `DirectoryClassSource`、`JrtClassSource`、`CompositeClassSource`。
- 新增 `com.cleanroommc.groovyscript.server.classindex`：
  - `LoaderClassSource`；
  - `ClassSourceFactory`；
  - `FilteringClassSource`。
- `ILanguageServerContext` 已改为暴露 `ClassSource`。
- `GroovyScriptLanguageServerContext` 已从 `LoadIndex.active()` 构建索引，不再执行 ClassGraph 扫描。
- `CompletionProvider` 已迁移到 `ClassSource`，方法签名改由 `Member.descriptor()` 生成。
- `GroovyReflectionUtils` 已改为 `Member + ASM Type + Launch.classLoader` 反射校验。
- `JavaBeanException` 已改为 `LoadIndex.membersOf()` + descriptor 反射。
- 已删除 `ClassGraphUtils`、`ScriptModContainer` URL hack 和 ClassGraph contained 依赖。
- Groovy 版本已修正为 `6.0.1`。
- 新增 JUnit 5 测试，覆盖 ASM 解析、目录、JRT、组合顺序、安全过滤、LoaderClassSource 和签名格式化。

自动验证结果：

```text
./gradlew build --console=plain
BUILD SUCCESSFUL
```

产物检查：

```text
build/libs/groovyscript-1.5.0.jar
  META-INF/libraries/groovy-6.0.1.jar
  META-INF/libraries/org.eclipse.lsp4j-0.20.1.jar
  META-INF/libraries/org.eclipse.lsp4j.jsonrpc-0.20.1.jar
  无 io/github/classgraph
  无 META-INF/libraries/classgraph-*.jar
```

仍需手动验证：

- dev `runClient` 下目录类、JDK 类、mod jar 类的实际补全；
- production jar 启动后连接编辑器；
- 静态星导入、hover、signature help 和 `JavaBeanException` 的实际回归；
- ClassGraph 基线与新实现的启动时间/RSS 对比。

### 12.6 启动时 Mixin classloader 问题

现象：

```text
MixinException: Attempted to init the mixin environment in the wrong classloader
  at MixinServiceLaunchWrapper.checkEnv
```

结论：`../Mixin` 的 `MixinServiceLaunchWrapper.checkEnv()` 对上游 LaunchWrapper 是正确的，问题不在这个检测本身。

实际根因是 dev runtime classpath 中 `zone.rong:mixinbooter:9.1` 排在 Outlands loader 之前。该 jar 内嵌旧版 Mixin 0.8.5、`MixinServiceLaunchWrapper` 和 service 文件，遮蔽了 Outlands 提供的 Mixin 0.8.7 与 `net.minecraftforge.mixin.service.MixinService`。ServiceLoader 因此选中旧 service，随后 `checkEnv()` 才报错。

已在 `build.gradle` 的 `runtimeClasspath` 中排除：

- `zone.rong:mixinbooter`：Outlands loader 已提供 MixinBooter API；
- `com.cleanroommc:strip-latest-forge-requirements`：其 `FMLModContainerMixin` 在 Outlands 下目标类已提前加载，继续启动会触发 `MixinTargetAlreadyLoadedException`。

排除后日志确认：

```text
SpongePowered MIXIN Subsystem Version=0.8.7
Mixin Service Class : net.minecraftforge.mixin.service.MixinService
```

原 classloader 异常已消失。CodeChickenLib 已切换到 Outlands `top.outlands:CodeChickenLib:3.4.1:deobf`。该版本改用 Outlands jar metadata 声明 AT：

```json
"jar": { "schemaVersion": 1, "at": ["ccl_at.cfg"] }
```

3.4.0 的 `FMLAT` manifest 缺陷和 `RenderItem.textureManager` 的 `IllegalAccessError` 均已消失，游戏可进入主菜单。

随后暴露的 Groovy 类加载器分裂也已定位并修复：

```text
ModuleNode is in unnamed module of loader 'app'
ModuleNodeAccessor is in unnamed module of loader net.minecraft.launchwrapper.LaunchClassLoader
ClassCastException: ModuleNode cannot be cast to ModuleNodeAccessor
```

根因不是 Mixin 检测，而是 Foundation 改变了 `LaunchClassLoader` 的父加载器策略：

- 上游 LaunchWrapper 1.11 的 `LaunchClassLoader` 使用 `super(sources, null)`，非 JDK 类默认由 LaunchClassLoader 自身加载；
- Outlands Foundation 1.2.0 使用 `super(sources, LaunchClassLoader.class.getClassLoader())`，即 app classloader 成为父加载器；
- Foundation 的 `ActualClassLoader.loadClass` 只对 `classLoaderInclusions` 中的包强制子加载，其余包仍走 parent-first；
- `com.cleanroommc.` 在 inclusion 列表中，因此 `ModuleNodeAccessor` 由 LaunchClassLoader 加载；
- `groovy.`、`org.codehaus.groovy.`、`org.apache.groovy.` 不在列表中，而 dev `runClient` 又把 `groovy-6.0.1.jar` 直接放在 JVM `-cp`，因此 `ModuleNode` 被 app classloader 抢先加载；
- Mixin 只能转换 LaunchClassLoader 加载的类，所以 `ModuleNode` 实际没有被 mixin，最终强转失败。

修复是在 `GroovyScriptCore` 的静态块中尽早加入所有 Groovy 包的 inclusion：

```java
ActualClassLoader.classLoaderInclusions.add("groovy.");
ActualClassLoader.classLoaderInclusions.add("org.codehaus.groovy.");
ActualClassLoader.classLoaderInclusions.add("org.apache.groovy.");
ActualClassLoader.classLoaderInclusions.add("groovyjarjarasm.");
ActualClassLoader.classLoaderInclusions.add("groovyjarjarantlr4.");
ActualClassLoader.classLoaderInclusions.add("groovyjarjarpicocli.");
```

`org.apache.groovy.` 也必须加入，否则 `ParserPluginFactory` 与 `Antlr4PluginFactory` 会分属两个加载器并触发 `VerifyError: Bad return type`。

类加载器分裂修复后，又完成了一轮 Groovy 6 / Outlands API 适配：

- `CachedClassFields/Methods/ConstructorsVisitor` 不再逐个替换 `invokedynamic`，而是整体替换 typed `initValue()` 方法体，避免 Groovy 6 stream pipeline 产生非法字节码；
- `ClassNodeResolverMixin` 改用 `@WrapOperation` 包装 Groovy 6 的 `readClassFile`，继续通过 `AsmDecompileHelper` 应用 Forge transformer 和 sided 类过滤；
- 适配 `Java8Mixin`、`MetaClassImplMixin`、`ResolveVisitorMixin` 的 Groovy 6 方法签名和实现；
- `OreDictionaryAccessor` 改为 Outlands 实际使用的 fastutil `Object2IntOpenHashMap` / `Int2ObjectOpenHashMap` 类型。

验证结果：

```text
./gradlew build --console=plain
BUILD SUCCESSFUL

./gradlew runClient --console=plain
Forge Mod Loader has successfully loaded 13 mods
```

`runClient` 已无 Mixin apply 失败、无脚本编译错误，游戏正常进入主菜单。
