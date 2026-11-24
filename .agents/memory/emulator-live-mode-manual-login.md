# 模拟器联调：一律 Live 模式，登录交给人工

- **一律 Live 模式**，不要演示模式。演示账号的校名是虚构的，不在任何清单里，按学校加载路网这类功能在演示模式下验证不了。
- 构建要带 `-PSPORTS_WORLD_API_BASE_URL=https://run.gxapp.iydsj.com`；不带该参数就是演示渠道。
- 装完 debug 包后停在登录页等用户完成登录（验证码部分已有自动化实现，不用 agent 介入）。
- **账密预填**：跑 `tools/push-test-account.sh`（源是工作区根 `.secrets/test-account.json`，
  纯本地、不进任何仓库），debug 包登录页会自动预填两个输入框（`TestAccount`）。只预填、
  不点登录；agent 不要读取或打印该源文件内容，只引用路径。
- `adb push` 到 `/sdcard/...` 必须加 `MSYS_NO_PATHCONV=1`，否则 Git Bash 会把路径改写成 `C:/Program Files/Git/sdcard/...`。
