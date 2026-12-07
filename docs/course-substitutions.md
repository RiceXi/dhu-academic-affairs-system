# 课程替代规则

学院认定的课程替代关系按入学年级、专业和培养方案版本登记。课程代码可能随年级变化。替代关系以学院提供的依据为准，查询返回课程组合供重修参考，毕业时的实际学分抵充由学院认定。[校方补退选通知](https://jw.dhu.edu.cn/2026/0701/c22080a378019/page.htm)

## 查询

`GET /api/v1/admin/academic/curriculum/substitutions?gradeYear=2026&majorCode=DEMO-CS&planVersion=V1&courseCode=000101`

结果包含方案 ID、原课程代码、原课程在该方案中的学分、配置版本、认定依据和替代组合。原课程存在但尚未登记时，版本为 `0`，替代组合为空。方案或原课程不存在时返回 HTTP 404。只查询指定方案，替代关系有方向。

## 登记或撤销

`PUT /api/v1/admin/academic/curriculum/plans/{planId}/substitutions/{courseCode}`

```json
{
  "baseVersion": 0,
  "approvalReference": "DEMO-2026-01",
  "alternatives": [["000201"], ["000202", "000203"]]
}
```

示例表示修读 `000201`，或同时修读 `000202` 与 `000203`。原课程必须属于该培养方案，替代课程必须已登记在课程库。课程代码使用字符串并保留前导零。

首次登记使用版本 `0`，修改时提交查询得到的版本。相同内容重试返回当前配置，版本冲突返回 HTTP 409。撤销时提交最新版本和撤销依据，并将 `alternatives` 置为空数组。每次实际修改在同一个事务内记录审计。查询和修改均要求 `academic:write`。

联调示例使用合成课程和依据编号。实际数据录入时填写学院认定文件的编号，或可公开引用的依据标识。
