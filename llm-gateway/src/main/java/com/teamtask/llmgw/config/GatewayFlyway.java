package com.teamtask.llmgw.config;

import org.flywaydb.core.Flyway;

import javax.sql.DataSource;

public final class GatewayFlyway {

    public static final String SCHEMA = "llmgw";
    public static final String TABLE = "flyway_history_llmgw";

    private GatewayFlyway() {
    }

    public static Flyway create(DataSource dataSource) {
        return create(dataSource, SCHEMA, TABLE);
    }

    public static Flyway create(DataSource dataSource, String defaultSchema, String table) {
        if (!SCHEMA.equals(defaultSchema)) {
            throw new IllegalStateException("Flyway default schema must be llmgw");
        }
        if (table == null || table.isBlank() || "flyway_schema_history".equals(table)) {
            throw new IllegalStateException("Flyway history table must be a dedicated llmgw table, not flyway_schema_history");
        }
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .schemas(SCHEMA, "obs")
                .defaultSchema(defaultSchema)
                .table(table)
                .createSchemas(true)
                .load();
        if (!SCHEMA.equals(flyway.getConfiguration().getDefaultSchema())
                || !table.equals(flyway.getConfiguration().getTable())) {
            throw new IllegalStateException("Flyway history table was not pinned to llmgw." + table);
        }
        return flyway;
    }
}