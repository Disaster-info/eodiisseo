package com.disasterinfo.eodiisseo.collection.service;

import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import com.disasterinfo.eodiisseo.collection.domain.CollectedRecord;
import com.disasterinfo.eodiisseo.disaster.service.VerifiedIncidentService;
import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

@EnabledIfEnvironmentVariable(named="EODIISSEO_SHELTER_VOLUME_TEST",matches="true")
class ShelterCollectionVolumePostgresTest {
    private static final String LOCAL = "jdbc:postgresql://127.0.0.1:55433/";

    @Test void fullSnapshotsAndUnchangedRescans() {
        String database = "shelter_volume_" + UUID.randomUUID().toString().replace("-","");
        var admin = new JdbcTemplate(new DriverManagerDataSource(LOCAL+"postgres","eodiisseo_audit",""));
        admin.execute("create database "+database);
        try {
            var ds = new DriverManagerDataSource(LOCAL+database,"eodiisseo_audit","");
            Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
            var db = new CountingDb(new JdbcTemplate(ds));
            var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            var writer = new CollectionRecordWriter(db,new ObjectMapper(),mock(VerifiedIncidentService.class));
            run(db,tx,writer,"SAFETYDATA_EARTHQUAKE_SHELTER",6770);
            run(db,tx,writer,"SAFETYDATA_EARTHQUAKE_HOUSING",8524);
            run(db,tx,writer,"SAFETYDATA_VICTIM_HOUSING",15946);
            run(db,tx,writer,"CIVIL_SHELTER",18861);
            assertEquals(50101,db.count("select count(*) from collection_raw_revision"));
            assertEquals(50101,db.count("select count(*) from shelter where active"));
        } finally {
            admin.execute("drop database "+database+" with (force)");
        }
    }

    private void run(CountingDb db, TransactionTemplate tx, CollectionRecordWriter writer, String endpoint, int size) {
        UUID source = (UUID) db.one("select source_id from data_source where endpoint_key=?",endpoint).get("source_id");
        var fields = endpoint.equals("CIVIL_SHELTER")
                ? Map.<String,Object>of("FCLT_NM","합성 민방위시설","LAT_EPSG4326",37.5,"LOT_EPST4326",127.0,
                        "FCLTLOC_GRND_UDGD","지하","OPER_STTS","사용중","LAST_MDFCN_PNT","20261201080000")
                : Map.<String,Object>of("VT_ACMDFCLTY_NM","합성 대피시설","LA","37.5","LO","127.0","USE_SE_CD","1");
        List<CollectedRecord> records = IntStream.range(0,size)
                .mapToObj(n -> new CollectedRecord("11110:"+n,fields)).toList();
        for (int pass = 1; pass <= 2; pass++) {
            int before = db.commands;
            var wall = new long[1];
            var start = System.nanoTime();
            var memory = ManagementFactory.getMemoryMXBean();
            long heapBefore = memory.getHeapMemoryUsage().getUsed();
            tx.executeWithoutResult(status -> {
                wall[0] = System.nanoTime();
                assertEquals(size,writer.save(source,endpoint,records,Instant.now()));
            });
            long end = System.nanoTime();
            System.out.printf("SHELTER_VOLUME %s pass=%d rows=%d elapsed_ms=%.2f tx_callback_to_commit_ms=%.2f sql=%d heap_before_mib=%.1f heap_after_mib=%.1f%n",
                    endpoint,pass,size,(end-start)/1e6,(end-wall[0])/1e6,db.commands-before,
                    heapBefore/1048576.0,memory.getHeapMemoryUsage().getUsed()/1048576.0);
        }
    }

    private static class CountingDb extends OwnedDatabase {
        private int commands;
        CountingDb(JdbcTemplate jdbc) { super(jdbc); }
        @Override public List<Map<String,Object>> rows(String sql,Object... args) {
            commands++;
            return super.rows(sql,args);
        }
        @Override public int update(String sql,Object... args) {
            commands++;
            return super.update(sql,args);
        }
        @Override public long count(String sql,Object... args) {
            commands++;
            return super.count(sql,args);
        }
    }
}
