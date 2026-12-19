package com.escuelaing.edu.co.distribuited_systems.batch_service.job.reader;

import com.escuelaing.edu.co.distribuited_systems.batch_service.config.NotificationBatchProperties;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.Client;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.item.ExecutionContext;
import org.springframework.batch.item.ItemStreamException;
import org.springframework.batch.item.ItemStreamReader;
import org.springframework.batch.item.database.JdbcPagingItemReader;
import org.springframework.batch.item.database.Order;
import org.springframework.batch.item.database.builder.JdbcPagingItemReaderBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.Map;

/**
 * Reader de una particion: lee los clientes con id en [minId, maxId] de la tabla {@code client},
 * paginado y ordenado por id (una pagina = un chunk).
 * <p>
 * Es {@code @StepScope}: Spring crea una instancia por particion con el rango que dejo
 * {@code ClientIdRangePartitioner} en el contexto del step. Al paginar por clave, el reader guarda en
 * cada commit hasta donde leyo ({@code clientReader.*} en BATCH_STEP_EXECUTION_CONTEXT), y un reinicio
 * continua desde ahi.
 */
@Component
@StepScope
public class ClientRangeItemReader implements ItemStreamReader<Client> {

    /** Nombre del reader: prefijo de las claves que guarda en el contexto del step. */
    public static final String NAME = "clientReader";

    private final JdbcPagingItemReader<Client> delegate;

    public ClientRangeItemReader(DataSource dataSource,
                                 NotificationBatchProperties properties,
                                 @Value("#{stepExecutionContext['minId']}") Long minId,
                                 @Value("#{stepExecutionContext['maxId']}") Long maxId) throws Exception {
        this.delegate = new JdbcPagingItemReaderBuilder<Client>()
                .name(NAME)
                .dataSource(dataSource)
                .selectClause("SELECT id, name, email")
                .fromClause("FROM client")
                .whereClause("WHERE id >= :minId AND id <= :maxId")
                .parameterValues(Map.of("minId", minId, "maxId", maxId))
                .sortKeys(Map.of("id", Order.ASCENDING))
                .pageSize(properties.chunkSize())
                .rowMapper(new DataClassRowMapper<>(Client.class))
                .build();
        this.delegate.afterPropertiesSet();
    }

    @Override
    public Client read() throws Exception {
        return delegate.read();
    }

    @Override
    public void open(ExecutionContext executionContext) throws ItemStreamException {
        delegate.open(executionContext);
    }

    @Override
    public void update(ExecutionContext executionContext) throws ItemStreamException {
        delegate.update(executionContext);
    }

    @Override
    public void close() throws ItemStreamException {
        delegate.close();
    }
}
