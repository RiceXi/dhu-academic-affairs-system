# #27 教务数据导入验收记录

2026-12-14 · 基线 70ab8e01b2c2dd2cb5c27ef02e90bb6daaa89b07 · 成员 C

[Issue #27](https://github.com/RiceXi/dhu-academic-affairs-system/issues/27) 的全量验收尚未达到关闭条件。春季演示覆盖范围及排除说明沿用 [阶段验收记录](https://github.com/RiceXi/dhu-academic-affairs-system/issues/27#issuecomment-7613531993)。

## 验收范围

| 数据集 | 验收分母及来源 | 核对字段 |
| --- | --- | --- |
| 课程目录 | 「公共查询 → 选课学期开设课程」的「全校／全部」，保留该学期全部分页和页面总数。本次官网学期清单登记 2000–2001 至 2026–2027 学年的春秋 54 个学期。 | 学期、原课程编号、名称、学分、开课学院、原表行号 |
| 教学班、课表字段 | 同一入口的「全校选课学期开设的所有教学班」及有权限的课程教学班明细。按学期和开课单位核对，可用全校分页与学院拆分互查。按来源选课序号对账。 | 教学班及选课序号、容量、申请和录取人数、分段起止周、单双周、星期、节次、地点、校区、教师及专业代号（来源提供且可复核时） |
| 培养方案 | 「公共查询 → 专业教学计划」按入学年级和专业或大类逐一登记，每套保留来源方案版本与全部分页。当前已登记 2021–2026 级，共 771 个年级与专业组合，最终分母受已授权的官网选项和方案版本清单约束。 | 年级、专业、版本、课程类别、性质、课程编号与学分、建议学期 1A–4B、学时、原表行号 |
| 先修关系 | 「公共查询 → 课程教学大纲」和经授权的可复核资料中明确列出的先修条款。登记课程编号、依据版本、准确的先修课程编号及生效范围。 | 源课、先修课、依据版本、生效范围、原文页或行。培养方案的建议学期仅作学习顺序参考。 |

信息公开网的教学计划说明和附件用于解释字段。若官网只给专业大类的共同课程，该页按该大类口径登记，包含专业的完整培养方案单独核对。官网未标记方案版本时，留档快照和版本待确认状态一并登记。

## 课程目录逐条回读

使用导入工具的 t08-4 解析器及隔离 MySQL。对每学期核对官网目录总数、原始编号集合、解析结果和全部数据库分页。文字比较采用导入器的 Unicode NFKC 和空白归一化规则。8 个批次的有效行全部匹配，批次重提均复用。纳入行缺失 0、多余 0、重复 0、字段差异 0。按原始分母统计，85 条缺失与 85 条待复核对应同一组开课学院为空的记录。原始编号无重复。

| 学期 | 官网行数 | 隔离库回读 | 原始分母缺失 | 待复核 |
| --- | ---: | ---: | ---: | ---: |
| 20262027S | 1,759 | 1,757 | 2 | 2 |
| 20262027A | 2,058 | 2,050 | 8 | 8 |
| 20252026S | 1,873 | 1,871 | 2 | 2 |
| 20252026A | 2,139 | 2,131 | 8 | 8 |
| 20242025S | 1,893 | 1,887 | 6 | 6 |
| 20242025A | 2,216 | 2,203 | 13 | 13 |
| 20232024S | 1,939 | 1,919 | 20 | 20 |
| 20232024A | 2,185 | 2,159 | 26 | 26 |
| **合计** | **16,062** | **15,977** | **85** | **85** |

各学期的全分母报告均为 REVIEW_REQUIRED。春季阶段验收排除的 2 行亦保留在全分母报告中。其余 46 个学期为 2000–2001 至 2022–2023 学年的春秋学期，开课目录尚无可对账的本地快照。

## 培养方案、教学班与先修关系

| 入学年级 | 官网专业或大类选项 | 已留明细页 | 缺明细页 |
| --- | ---: | ---: | ---: |
| 2021 | 117 | 0 | 117 |
| 2022 | 118 | 0 | 118 |
| 2023 | 129 | 0 | 129 |
| 2024 | 129 | 0 | 129 |
| 2025 | 139 | 0 | 139 |
| 2026 | 139 | 24 | 115 |
| **合计** | **771** | **24** | **747** |

- 24 页识别到 1,357 条课程行。1,089 条经 UTF-8 CSV 预检通过，268 条未标建议学期，按原表行号待复核，已识别编号无重复。其余年级和专业的缺页名单保留于本地。信息公开网的 6 个说明页面或附件复跑得到 0 条可入库的完整专业方案课程。
- 2026 级数学与应用数学抽取 3 门春季课程，保存隔离库草稿并用 ImportReadback 回读。课程编号、名称、学分、建议学期、学时及来源定位一致。完整培养方案验收仍为 0 套，原表分类与课程性质、最低学分要求和版本仍需核对。
- 教学班已回读 20262027S 的 3 门课、5 个班，以及 20262027A 的 4 门课、6 个班。11 个班的编号、容量、人数、原表行位置及上课安排匹配，样本缺失、多余、重复和复核条数均为 0。春季原样 `2-16双周` 回读为第 2–16 周偶数周，周五第 3–4 节。54 个学期均缺全校教学班明细的完整分母。教师、校区及专业限制需补经授权的来源代号或依据后逐条确认。
- 先修关系缺少可核对的真实来源条目与范围清单，真实应入库数和差异仍待确定。

数据库中的学期边界和院系映射为本次隔离验证的配置。审核方可以用本地源索引、导入批次回执和审计编号复查此次结果。通过 40 项导入工具测试、导入工具和后端构建。

## 复现

在仓库根目录用 Java 21 或兼容版本运行。以下 PowerShell 示例中的文件名和来源时间需填授权留档的实际值。将 `$work` 设为仓库外目录，HTML 输入置于该目录的 raw/dhu 下。SHA-256 按保存后的 UTF-8 原始字节计算。

~~~powershell
$work = '<仓库外验收目录>'
$term = '20262027S'
$stamp = '<原始获取时间，ISO 8601>'
Get-FileHash -Algorithm SHA256 -LiteralPath "$work/raw/dhu/catalog.html"
.\mvnw.cmd -pl tools/dhu-importer compile exec:java "-Dexec.args=offerings --data-dir `"$work`" --file `"$work/raw/dhu/catalog.html`" --term $term --scope whole-term --complete catalog --fetched-at $stamp"
.\mvnw.cmd -pl tools/dhu-importer compile exec:java "-Dexec.args=import-audit --data-dir `"$work`" --manifest `"$work/full-preview-manifest.json`""
.\mvnw.cmd -pl tools/dhu-importer compile exec:java "-Dexec.args=catalog-batch --data-dir `"$work`" --report `"$work/reports/dhu/<解析批次>/offering-preview.json`" --raw-file-id dhu/catalog.html --reviewed-codes `"$work/catalog-reviewed-codes.json`""
~~~

目录通过 [开课目录批次 API](course-catalog-import.md) 预览、保存和回读。培养方案将已复核的 CSV 用 `csv --dataset curriculum` 预检，随后运行 `curriculum-draft` 并按 [培养方案 API](curriculum-draft-import.md) 保存。教学班用 `offerings --complete classes` 预检和 `teaching-draft` 生成草稿，按 [教学任务 API](teaching-task-import.md) 保存。完整来源和业务阶段应分别记录。只为全量采集过的表声明 `complete`；目标清单按官方页面总数独立登记 `expectedRows` 和可复核的 `expectedKeys`。

将保存结果的 `batchIds`、`planId` 或教学班范围填入本地回读清单的 `readback` 字段。用当前隔离环境的管理员令牌设置 `DHU_IMPORT_API_TOKEN`，再执行以下命令。

~~~powershell
.\mvnw.cmd -pl tools/dhu-importer compile exec:java "-Dexec.args=import-audit --data-dir `"$work`" --manifest `"$work/readback-manifest.json`" --api-base-url http://127.0.0.1:<隔离实例端口>"
.\mvnw.cmd -pl tools/dhu-importer test
python scripts/check_markdown_links.py
~~~

[导入工具手册](../tools/dhu-importer/README.md)及[数据源登记](data-sources/dhu.md)涵盖清单格式和退出条件。原始快照、标准文件和逐条报告留在仓库外，索引保留稳定 URL、带时区获取时间、快照 SHA-256、解析器版本、原表行位置、解析批次、数据库批次和审计编号。CSV 另有派生文件 SHA-256 及原表行映射。官网本次返回会话过期，需要已授权的有效会话或正式导出才能继续采集。
