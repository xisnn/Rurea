# 随仓库保存的依赖

`xlsx-0.20.3.tgz` 是 SheetJS 官方发布包，来自 <https://cdn.sheetjs.com/xlsx-0.20.3/xlsx-0.20.3.tgz>
（SHA-256 `8dc73fc3b00203e72d176e85b50938627c7b086e607c682e8d3c22c02bb99fe8`，Apache-2.0）。

npm 上的 `xlsx` 停在 0.18.5，含 CVE-2023-30533 和 CVE-2024-22363，官方不再往 npm 发布。
不要改回 npm 版本；升级时替换这里的文件，再运行 `npm install ./vendor/<新文件>`。
