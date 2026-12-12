package com.teamtask.org;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
@Transactional
public class DeptRepository {

    private final JdbcTemplate jdbc;

    public DeptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(long tenantId, long id, Long parentId, String name) {
        jdbc.update(
                """
                INSERT INTO biz.org_dept (tenant_id, id, parent_id, name, deleted)
                VALUES (?, ?, ?, ?, false)
                """,
                tenantId, id, parentId, name);
        jdbc.update(
                """
                INSERT INTO biz.org_dept_closure (tenant_id, ancestor_id, descendant_id, depth)
                SELECT c.tenant_id, c.ancestor_id, ?, c.depth + 1
                FROM biz.org_dept_closure c
                WHERE c.tenant_id = ? AND c.descendant_id = ?
                UNION ALL
                SELECT ?, ?, ?, 0
                """,
                id, tenantId, parentId, tenantId, id, id);
    }

    public Optional<DeptRow> find(long tenantId, long id) {
        List<DeptRow> rows = jdbc.query(
                """
                SELECT d.id, d.tenant_id, d.parent_id, d.name, d.deleted,
                       COALESCE((
                           SELECT MAX(c.depth) FROM biz.org_dept_closure c
                           WHERE c.tenant_id = d.tenant_id AND c.descendant_id = d.id
                       ), 0) AS depth
                FROM biz.org_dept d
                WHERE d.tenant_id = ? AND d.id = ?
                """,
                (rs, rowNum) -> new DeptRow(
                        rs.getLong("id"),
                        rs.getLong("tenant_id"),
                        (Long) rs.getObject("parent_id"),
                        rs.getString("name"),
                        rs.getInt("depth"),
                        rs.getBoolean("deleted")),
                tenantId, id);
        return rows.stream().findFirst();
    }

    public int depthOf(long tenantId, long id) {
        Integer depth = jdbc.queryForObject(
                """
                SELECT COALESCE(MAX(depth), 0)
                FROM biz.org_dept_closure
                WHERE tenant_id = ? AND descendant_id = ?
                """,
                Integer.class,
                tenantId, id);
        return depth == null ? 0 : depth;
    }

    public List<Long> descendantIds(long tenantId, long ancestorId) {
        return jdbc.query(
                """
                SELECT c.descendant_id
                FROM biz.org_dept_closure c
                JOIN biz.org_dept d ON d.tenant_id = c.tenant_id AND d.id = c.descendant_id
                WHERE c.tenant_id = ? AND c.ancestor_id = ? AND d.deleted = false
                ORDER BY c.depth, c.descendant_id
                """,
                (rs, rowNum) -> rs.getLong(1),
                tenantId, ancestorId);
    }

    public List<DeptRow> list(long tenantId, List<Long> limitToIds, int offset, int limit) {
        StringBuilder sql = new StringBuilder(
                """
                SELECT d.id, d.tenant_id, d.parent_id, d.name, d.deleted,
                       COALESCE((
                           SELECT MAX(c.depth) FROM biz.org_dept_closure c
                           WHERE c.tenant_id = d.tenant_id AND c.descendant_id = d.id
                       ), 0) AS depth
                FROM biz.org_dept d
                WHERE d.tenant_id = ? AND d.deleted = false
                """);
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (limitToIds != null) {
            if (limitToIds.isEmpty()) {
                return List.of();
            }
            sql.append(" AND d.id IN (");
            sql.append(String.join(",", limitToIds.stream().map(id -> "?").toList()));
            sql.append(")");
            args.addAll(limitToIds);
        }
        sql.append(" ORDER BY d.id LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql.toString(), (rs, rowNum) -> new DeptRow(
                rs.getLong("id"),
                rs.getLong("tenant_id"),
                (Long) rs.getObject("parent_id"),
                rs.getString("name"),
                rs.getInt("depth"),
                rs.getBoolean("deleted")), args.toArray());
    }

    public long count(long tenantId, List<Long> limitToIds) {
        StringBuilder sql = new StringBuilder(
                "SELECT count(*) FROM biz.org_dept d WHERE d.tenant_id = ? AND d.deleted = false");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (limitToIds != null) {
            if (limitToIds.isEmpty()) {
                return 0;
            }
            sql.append(" AND d.id IN (");
            sql.append(String.join(",", limitToIds.stream().map(id -> "?").toList()));
            sql.append(")");
            args.addAll(limitToIds);
        }
        Long total = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return total == null ? 0 : total;
    }
}
