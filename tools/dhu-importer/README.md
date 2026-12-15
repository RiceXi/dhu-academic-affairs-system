# 公开教学计划导入工具

T07 / DATA-02，关联 [Issue #22](https://github.com/RiceXi/dhu-academic-affairs-system/issues/22)。运行时需要 Java 21 和仓库的 Maven Wrapper。解析结果为待审核批次，全程无需连接业务数据库。

## 导入

在仓库根目录运行。默认只访问所声明来源的公开 HTTPS 域名，不携带账号或会话信息。一次执行获取一份文件。

```powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=--source-id dhu-public-plans --source-url https://xxgk.dhu.edu.cn/_t2986/2026/1019/c19011a382719/page.htm'
```

导入已保存的公开文件时，追加 `--file <路径>` 和 `--fetched-at <原始获取时间>`。获取时间使用 ISO 8601，如 `2026-12-02T08:00:00+08:00`。源 URL 继续填原始公开地址。包含空格的文件路径或专业名在 `exec.args` 中使用双引号。使用 `--data-dir <路径>` 可选择其他本地输出根目录。

单份文件确实只覆盖某个入学年级、专业和方案版本时，可指定 `--grade-year`、`--major`、`--plan-version` 补齐文件中未提供的字段。跨年级或专业的文件应提供逐行字段，缺失项交人工校验。

## 输出

- `data/raw/dhu/<sourceId>/<sha256>.<pdf|html>` 保存原始字节快照。
- `data/normalized/dhu/<batchId>/curriculum-courses.jsonl` 保存校验通过的候选课程，每行包含来源和位置。
- `data/reports/dhu/<batchId>/import-summary.json` 保存来源登记、解析版本、默认字段、公开 PDF 链接、结果和计数。该文件最后发布。
- 同一批次的 `rejected-records.json` 包含需要手工复核的字段、原因及位置。PDF 使用物理页码和文本行号，HTML 使用表格与表内行号，均从 1 起算。原始文件、候选和报告位于 Git 忽略目录。

同一 URL、源文件字节、解析器版本和默认字段写入同一批次。再次执行可复用结果。内容或默认字段发生变化时生成新批次，保留之前的结果供对比。状态 `REVIEW_REQUIRED` 时需要人工复核，候选行也应在正式导入前审核。

## 版式

- 支持 HTML 表格的常见表头、跨行或跨列标记，以及 `1A–4B` 学期列。多个学期同时标记的行需复核。
- 支持具有可选中文本层、列头和单行课程记录的 PDF。扫描件、疑似跨行记录和无法对齐的续页进入人工复核。公开手册中的示例表如缺少建议学期，工具保留来源位置，供复核后补齐。
- 公开 HTML 若只引用 PDF 附件，报告会提示另行处理。官网嵌入式 PDF 查看器和普通附件链接会被记录到 `attachmentUrls`，可用同一命令按 URL 单独采集。

## 开课与教学班离线预览

T08 读取已脱敏的本地 HTML 表格。输入可包含课程目录、教学班或两种表格，文件放在 Git 忽略目录。学期使用 T05 编号，获取时间为原始导出时间。

```powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=offerings --file data/raw/dhu/offerings.html --term 20262027A --fetched-at 2026-12-02T14:22:00+08:00'
```

- 课程目录支持课程名称、课程代码、学分和开课学院。教学班需有独立的课程编号和选课序号或教学班号。
- 支持分别提供容量、申请人数、录取人数，或提供 `最大/申请/已录` 一列。上课周次支持 `1-16周`、`2-16双周`、`1-15单周` 和 `2-16周(双)` 等写法，星期和节次支持 `周一.2.3.4节`。官网嵌套的周次、时间和地点表按分段解析，草稿中可保留空地点或未排课状态。缺少必要周次或时间的部分安排、无法对齐的额外上课段和字段冲突进入复核。
- 周次可写成 `第4周` 或 `1-3,5-9周`。明确列出的节次按数字排序。同一教学班的嵌套表内若两段在周次、单双周、星期、节次和地点上完全一致，只保留一段；同地点的部分重叠、缺节次和实际人数超过容量继续进入复核。
- 预览写到 `data/reports/dhu/<batchId>/offering-preview.json`，包含课程目录、教学班候选、复核位置、来源及输入 SHA-256。任课教师可用 `教师代号` 提交，姓名列不进入报告。

### 比较开课快照

为基准快照和后续快照指定同一个 `--scope`。例如 `whole-term` 代表全学期，`school-cs` 代表固定学院范围。确认导出覆盖该范围内的全部记录后，按实际覆盖的表格声明 `--complete catalog`、`--complete classes` 或 `--complete both`。筛选结果或部分样本省略 `--complete`。

```powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=offerings --file data/raw/dhu/offerings-before.html --term 20262027A --fetched-at 2026-12-02T14:22:00+08:00 --scope whole-term --complete both'
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=offerings --file data/raw/dhu/offerings-after.html --term 20262027A --fetched-at 2026-12-03T14:22:00+08:00 --scope whole-term --complete both --compare-to data/reports/dhu/<基准批次ID>/offering-preview.json'
```

- 将示例中的基准路径替换为第一条命令输出的预览路径。两份预览必须来自同一来源、学期和范围。指定范围后，按原导出时间重跑会复用同一批次，相同内容在不同时间导出会产生不同批次。
- 差异报告 `offering-diff-from-<基准批次ID>.json` 写在新快照目录。报告按课程编号和教学班标识匹配，列出新增、修改前后值和删除候选，并统计未变化的记录。行位置变化不会产生修改。
- 两份快照都声明对应表格完整、表头可识别、没有待复核项且标识可比较时，缺失记录才能列为删除候选。其他情况统计在 `unconfirmedMissing`，原因见 `deletionGuards`。无范围的旧预览可与无范围的预览比较，此时缺失项全部待确认。
- 差异报告用于复核。命令保留原预览，全程离线运行。

## 人工 CSV 预览

T09 本地命令读取 UTF-8 逗号分隔文件，支持 BOM 和带引号的字段。可使用[仓库模板](../../data/schemas/README.md#t09-人工-csv-模板)的英文表头，或使用公开资料常见的中文表头。每次导入选择一种数据集。

```powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=csv --dataset classes --file data/schemas/manual-classes.csv --term 20262027A --fetched-at 2026-12-02T14:22:00+08:00'
```

- `--dataset curriculum` 读取培养方案课程，逐行提供年级、专业和方案版本。`--dataset catalog` 和 `--dataset classes` 读取课程目录和教学班，须提供 `--term`。CSV 若含学期列，其非空值必须与命令学期一致。
- 自定义表头可用 `--mapping <JSON文件>` 指定。JSON 的键是原 CSV 表头，值是模板字段名。例如将 `课程标识` 映射到 `courseCode`，将 `标题` 映射到 `courseName`。未识别的额外列会忽略，重复映射和找不到的自定义表头会报错。
- `--fetched-at` 填写原始资料交接时间。若有稳定公开来源，可通过 `--source-url` 提供 HTTPS 地址，省略时使用人工批次的 URN。
- 预览位于 `data/reports/dhu/<batchId>/csv-preview.json`，含有效记录、复核项、批次状态和来源信息。每条复核项记录原因、适用字段和从 1 开始的物理行号。引号内可换行，记录位置仍指向该记录起始行。读取遇到无法确认字段边界的引号错误时，保留前面可解析的记录，并将预览标为 `REVIEW_REQUIRED`。
- 同一来源、数据集、学期、映射、内容和解析版本复用原批次与交接时间。原文件按内容哈希保存到 `data/raw/dhu/manual-csv/`。实际导入文件和映射放在 Git 忽略目录。预览全程离线。

## 生成培养方案草稿请求

T10 从没有待复核项的培养方案批次中，按原始年级、专业名称和版本选取一个方案。支持人工 CSV 的 `csv-preview.json`，也支持公开 PDF 或 HTML 的 `import-summary.json` 和同批次标准记录。将示例里的批次路径和专业编号替换为本地报告路径和 T05 登记的专业编号。

```powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=curriculum-draft --report data/reports/dhu/<批次ID>/csv-preview.json --grade-year 2026 --major 演示专业 --major-code DEMO-MAJOR --plan-version v1'
```

生成的 `curriculum-draft-<哈希>.json` 保存于同批次报告目录，可提交到[培养方案预览和草稿接口](../../docs/curriculum-draft-import.md)。文件保留课程行位置及批次来源。若原始资料使用自定义表头，培养方案 CSV 可映射到 `totalHours`、`inClassHours`、`outClassHours`、`computerHours` 和 `labHours`，缺省时保留空值。

## 生成开课目录入库请求

复核 `offering-preview.json` 或开课目录的 `csv-preview.json` 后运行 `catalog-batch`，将请求提交到[开课目录批次接口](../../docs/course-catalog-import.md)。HTML 原文件放在 `data/raw`，用 `--raw-file-id` 提供相对该目录的文件标识。CSV 使用预览报告自带的文件标识。工具会重新核对原文件哈希。

```powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=catalog-batch --report data/reports/dhu/<批次ID>/offering-preview.json --raw-file-id dhu/catalog.html --reviewed-codes data/reports/approved-codes.json'
```

`--reviewed-codes` 指向复核通过的课程编号 JSON 数组，例如 `["010011","010012"]`。预览中有待复核行时必须提供该数组。数组只接受出现在预览有效记录里的编号，原始待复核记录继续保留。没有待复核项时可省略数组，生成请求使用全部有效记录。输出 `catalog-batch-<哈希>.json` 保留原始来源、课程编号前导零和行位置。

## 生成教学任务草稿请求

先取得拟导入课程在同一学期和学院下的全部教学班。对本地 HTML 使用 `offerings --scope course-010011 --complete classes` 生成预览。处理多门课程的完整明细时，范围名称应与实际覆盖范围一致。批次如有待复核项，先处理复核。人工 CSV 使用 `csv --dataset classes` 生成预览，由操作人确认该课程明细完整。

```powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=teaching-draft --report data/reports/dhu/<批次ID>/offering-preview.json --course-code 010011 --department-code DEMO-DEP --raw-file-id dhu/sections.html'
```

将示例路径和代码替换为实际值。HTML 的 `--raw-file-id` 是相对于 `data/raw` 的文件标识，命令会核对原文件和报告的 SHA-256。使用 `csv-preview.json` 时从报告读取来源。`teaching-draft-<哈希>.json` 只包含指定课程，可提交到[教学任务草稿接口](../../docs/teaching-task-import.md)。

## 全量导入对账

用一个本地清单登记验收目标和所用报告。下面使用合成数据，文件路径相对于清单所在目录。多个目标可以引用同一份预览。

```json
{
  "targets": [
    {
      "dataset": "curriculum",
      "gradeYear": 2026,
      "major": "演示专业",
      "planVersion": "v1",
      "expectedRows": 1,
      "reports": ["<培养方案批次ID>/import-summary.json"]
    },
    {
      "dataset": "catalog",
      "term": "20262027A",
      "scope": "whole-term",
      "expectedRows": 2,
      "expectedKeys": ["010011", "010012"],
      "importedRows": 2,
      "reports": ["<开课批次ID>/offering-preview.json"]
    }
  ]
}
```

```powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=import-audit --manifest data/reports/dhu/acceptance-manifest.json'
```

- 培养方案可使用公开文件报告或人工 CSV 预览。专业名称和版本填写来源记录中的值。开课目录及教学班分别使用 `catalog` 和 `classes`，可引用 HTML 或对应的 CSV 预览。HTML 报告的学期及 `--scope` 须与目标一致，CSV 的覆盖范围由清单填写人确认。
- 使用独立来源填写 `expectedRows`。可用 `expectedKeys` 比较具体记录，课程使用课程编号，教学班优先使用 `selection/000031`，只有班级序号时使用 `class/010011/01/演示学院`。缺少报告的目标填空数组。
- 导入后用系统保存结果核对数量，再填 `importedRows`。报告列出批次、缺失或多余的编号、重复、待复核行位置及数量差异。同一批次重复引用只计一次。
- `REVIEW_REQUIRED` 表示有缺项、重复、待复核记录或数量差异。`READY_FOR_IMPORT` 表示预览与清单相符，还没有提交已入库数量。`COUNTS_MATCH` 表示计数一致。离线模式生成 `data/reports/dhu/import-audit-<哈希>.json`。

### 从本项目回读入库记录

正式验收时，在清单的目标对象中用 `readback` 替代 `importedRows`。以下以合成范围为例：

- 培养方案目标填写 `"readback": {"planId": 17, "majorCode": "DEMO-SE"}`。ID 取自培养方案保存结果，回读时核对专业编号、入学年级和方案版本。原清单的 `major` 继续使用预览中的专业名。
- 开课目录目标填写 `"readback": {"batchIds": [21, 22]}`。用同一目标范围内各批次保存结果返回的 ID，工具会核对学期并读取每个批次的所有分页。对账覆盖清单声明的批次。先核对批次清单是否覆盖验收范围。
- 教学班目标填写 `"readback": {}` 读取整个学期，或填写 `"readback": {"courseCode": "010011", "departmentNames": {"DEMO-CS": "演示学院"}}` 读取指定课程。映射把系统院系代码转成预览里的原名称，供缺少选课序号时匹配 `class/课程代码/班级序号/学院`。保留编号的前导零。

在当前终端设置本项目的 `DHU_IMPORT_API_TOKEN` 环境变量，使用具备 `academic:write` 权限的访问令牌。运行以下命令并将 URL 替换为本项目部署入口：

```powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java '-Dexec.args=import-audit --manifest data/reports/dhu/acceptance-manifest.json --api-base-url http://127.0.0.1:8088'
```

工具通过 GET 回读。它会优先和验收清单的 `expectedKeys` 比较。省略该字段时使用预览中的有效编号作为基准。报告的 `readback` 段记录实际读取的方案、批次或教学任务 ID，以及读回记录数、唯一编号数、缺失、多余和重复编号。所有目标完成编号回读且无差异时，总状态为 `READBACK_MATCH`。混用人工核对数量的目标时，总状态最多为 `COUNTS_MATCH`。

请在目标批次和教学任务保存完成后对账。请求失败、分页不完整或回读对象与目标范围不符时，命令报错且不写入本次验收报告。令牌只用于请求头，报告保存在本地。
