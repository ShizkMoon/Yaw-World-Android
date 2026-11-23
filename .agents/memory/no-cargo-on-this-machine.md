# 本机没装 cargo

`core/` 是 Rust crate，但本机**没有 cargo**（不在 PATH，也找不到 `~/.cargo`）。

**所以 core 的测试在本机跑不了。不要声称「core 测试通过」**——要么先装工具链，要么如实说明
未验证。

`.so` 是预编译入库的（`client/app/src/main/jniLibs/*/libcampusrun_core.so`），所以客户端能
构建、能用，只是改不了 core 且验不了它。
