package ru.electroshop.monitoring.diagnostics.dto;

import java.util.List;

/** Method with the equipment types it is applied to (type_method). */
public record MethodDto(Integer id, String code, String name, Integer regulationId, String regulationCode,
                        String clause, String version, List<TypeLink> types) {
    public record TypeLink(Integer typeId, boolean active) {
    }
}
