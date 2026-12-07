# 数据目录规范

本目录只提交数据模型、导入模板、脱敏夹具和说明文档，不提交原始教务数据。

```text
data/
├─ README.md
├─ schemas/          # JSON Schema、CSV 模板和字段映射
├─ fixtures/         # 人工构造或彻底脱敏的小规模测试数据
├─ raw/              # 本地原始快照，已被 .gitignore 忽略
├─ normalized/       # 本地标准化结果，已被 .gitignore 忽略
└─ reports/          # 本地导入报告，已被 .gitignore 忽略
```

规则：

- `raw/`、`normalized/` 和 `reports/` 默认不进入 Git。
- `fixtures/` 只能包含合成数据或彻底脱敏的数据。
- 每条夹具记录标明来源类型和脱敏方式。
- 不提交个人成绩、个人课表、学号、姓名、Cookie、Token 和真实数据库导出。
- 公开教学计划引用优先保存来源 URL、获取时间和哈希，不在仓库复制不必要的大文件。

公开教学计划的 PDF/HTML 快照、候选记录和人工复核报告由 [T07 导入工具](../tools/dhu-importer/README.md) 生成。
