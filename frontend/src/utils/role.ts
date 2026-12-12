export function roleLabel(roles: readonly string[]): string {
  if (roles.includes('SUPER_ADMIN')) return '超级管理员';
  if (roles.includes('DEPT_LEADER')) return '部门主管';
  return '员工';
}
