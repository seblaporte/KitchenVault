package fr.seblaporte.kitchenvault.mapper;

import fr.seblaporte.kitchenvault.ai.service.EmbeddingIndexRunStore;
import fr.seblaporte.kitchenvault.generated.model.AdminStatsDto;
import fr.seblaporte.kitchenvault.generated.model.EmbeddingIndexRunDto;
import fr.seblaporte.kitchenvault.generated.model.EmbeddingIndexStatusDto;
import fr.seblaporte.kitchenvault.service.StatsService;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Mapper(componentModel = "spring")
public interface StatsMapper {

    @Mapping(target = "lastSuccessfulSyncAt", expression = "java(toOffsetDateTime(stats.lastSuccessfulSyncAt()))")
    AdminStatsDto toDto(StatsService.AdminStats stats);

    default EmbeddingIndexStatusDto toDto(StatsService.EmbeddingIndexStatus status) {
        if (status == null) {
            return null;
        }
        return new EmbeddingIndexStatusDto()
                .indexedRecipes(status.indexedRecipes())
                .recipeCount(status.recipeCount())
                .lastRun(toDto(status.lastRun()));
    }

    default EmbeddingIndexRunDto toDto(EmbeddingIndexRunStore.Run run) {
        if (run == null) {
            return null;
        }
        return new EmbeddingIndexRunDto()
                .startedAt(toOffsetDateTime(run.startedAt()))
                .completedAt(toOffsetDateTime(run.completedAt()))
                .status(EmbeddingIndexRunDto.StatusEnum.valueOf(run.status().name()))
                .indexedRecipes(run.indexedRecipes())
                .errorCode(run.errorCode())
                .errorMessage(run.errorMessage());
    }

    default OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
