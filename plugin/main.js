// VDisp ToolPkg 入口
// 宿主注册阶段会执行 main.js 并调用其导出的 registerToolPkg()；
// 子包工具全部在 packages/vdisp_tools.js 的 METADATA 中声明。

function registerToolPkg() {
    // 本包不注册 UI 模块/钩子，工具由子包提供。
    return true;
}

exports.registerToolPkg = registerToolPkg;
