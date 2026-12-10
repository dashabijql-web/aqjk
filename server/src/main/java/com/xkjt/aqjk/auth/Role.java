package com.xkjt.aqjk.auth;

/**
 * 4 种角色（第八轮评审，用户 12-09 22:50 定）。能看哪些矿另外记（{@code scope_type} + {@code sys_user_mine}），和角色无关。
 * <ul>
 * <li>VIEWER 看屏：首页大屏、单矿页、实时报警、测点历史等，只读、不能导出</li>
 * <li>OPERATOR 调度：VIEWER 全部 + 导出 Excel（通用账号 xkjt 就是这个 + 全部矿）</li>
 * <li>ADMIN 管理员：管账号；看不到业务数据、看不到审计</li>
 * <li>AUDITOR 审计员：只看审计；看不到业务数据、不能管账号</li>
 * </ul>
 * 第二阶段没有网页上的账号管理、审计页，管理员、审计员只在服务器本机用命令行（网页登录直接拒绝并提示）。
 */
public enum Role {
    VIEWER("看屏", true, false),
    OPERATOR("调度", true, true),
    ADMIN("管理员", false, false),
    AUDITOR("审计员", false, false);

    private final String label;
    private final boolean business;
    private final boolean export;

    Role(String label, boolean business, boolean export) {
        this.label = label;
        this.business = business;
        this.export = export;
    }

    public String label() { return label; }

    /** 能看业务数据（大屏、查询）：VIEWER、OPERATOR。 */
    public boolean business() { return business; }

    /** 能导出 Excel：OPERATOR。 */
    public boolean canExport() { return export; }

    /** 能用"记住我"：只有 VIEWER、OPERATOR（管理员、审计员每次都要输密码）。 */
    public boolean canRememberMe() { return business; }

    /** 第二阶段能不能在网页上登录（管理员、审计员只用命令行）。 */
    public boolean webLogin() { return business; }

    public String authority() { return "ROLE_" + name(); }
}
