package ru.electroshop.monitoring.collector.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.collector.dto.EquipmentDto;
import ru.electroshop.monitoring.collector.dto.EquipmentRequest;
import ru.electroshop.monitoring.collector.dto.EquipmentTypeDto;
import ru.electroshop.monitoring.collector.dto.ParameterDto;
import ru.electroshop.monitoring.collector.dto.ParameterRequest;
import ru.electroshop.monitoring.collector.dto.PassportValueDto;
import ru.electroshop.monitoring.collector.dto.TypeParameterDto;
import ru.electroshop.monitoring.collector.dto.TypeParameterRequest;
import ru.electroshop.monitoring.collector.entity.Equipment;
import ru.electroshop.monitoring.collector.entity.EquipmentParameter;
import ru.electroshop.monitoring.collector.entity.EquipmentType;
import ru.electroshop.monitoring.collector.entity.Parameter;
import ru.electroshop.monitoring.collector.entity.ParameterValue;
import ru.electroshop.monitoring.collector.entity.TypeParameter;
import ru.electroshop.monitoring.collector.repository.CollectorQueries;
import ru.electroshop.monitoring.collector.repository.EquipmentParameterRepository;
import ru.electroshop.monitoring.collector.repository.EquipmentRepository;
import ru.electroshop.monitoring.collector.repository.EquipmentTypeRepository;
import ru.electroshop.monitoring.collector.repository.ParameterRepository;
import ru.electroshop.monitoring.collector.repository.ParameterValueRepository;
import ru.electroshop.monitoring.collector.repository.TypeParameterRepository;
import ru.electroshop.monitoring.common.audit.AuditPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** CRUD of the configuration tables owned by the collector (equipment*, parameter, type_parameter, parameter_value). */
@Service
public class ConfigurationService {
    private final EquipmentTypeRepository types;
    private final EquipmentRepository equipment;
    private final ParameterRepository parameters;
    private final TypeParameterRepository typeParameters;
    private final EquipmentParameterRepository equipmentParameters;
    private final ParameterValueRepository values;
    private final CollectorQueries queries;
    private final ObjectProvider<AuditPublisher> audit;

    public ConfigurationService(EquipmentTypeRepository types, EquipmentRepository equipment,
                                ParameterRepository parameters, TypeParameterRepository typeParameters,
                                EquipmentParameterRepository equipmentParameters, ParameterValueRepository values,
                                CollectorQueries queries, ObjectProvider<AuditPublisher> audit) {
        this.types = types;
        this.equipment = equipment;
        this.parameters = parameters;
        this.typeParameters = typeParameters;
        this.equipmentParameters = equipmentParameters;
        this.values = values;
        this.queries = queries;
        this.audit = audit;
    }

    // ---------------- equipment types ----------------

    public List<EquipmentTypeDto> equipmentTypes() {
        return types.findAll().stream()
                .map(t -> new EquipmentTypeDto(t.getId(), t.getCode(), t.getName(), t.getDescription()))
                .sorted((a, b) -> a.code().compareTo(b.code())).toList();
    }

    // ---------------- equipment ----------------

    public List<EquipmentDto> equipmentList() {
        return queries.equipment(null);
    }

    public EquipmentDto equipment(String code) {
        List<EquipmentDto> l = queries.equipment(code);
        if (l.isEmpty()) {
            throw new NotFoundException("Оборудование " + code + " не найдено");
        }
        EquipmentDto e = l.getFirst();
        return new EquipmentDto(e.id(), e.code(), e.name(), e.typeCode(), e.typeName(), e.parentCode(), e.location(),
                e.commissionedAt(), e.status(), queries.passport(e.id()));
    }

    @Transactional
    public EquipmentDto createEquipment(EquipmentRequest r) {
        if (r.code() == null || r.code().isBlank()) {
            throw new IllegalArgumentException("Не задан код оборудования");
        }
        if (equipment.existsByCode(r.code())) {
            throw new ConflictException("Оборудование " + r.code() + " уже существует");
        }
        EquipmentType type = type(r.typeCode());
        Equipment e = new Equipment();
        e.setTypeId(type.getId());
        e.setCode(r.code().trim());
        apply(e, r);
        e = equipment.saveAndFlush(e);
        for (TypeParameter tp : typeParameters.findByTypeId(type.getId())) {
            ensureEquipmentParameter(e.getId(), tp.getParameterId());
        }
        audit("CREATE", "equipment", e.getId().longValue(), Map.of("code", e.getCode()));
        return equipment(e.getCode());
    }

    @Transactional
    public EquipmentDto updateEquipment(String code, EquipmentRequest r) {
        Equipment e = equipment.findByCode(code)
                .orElseThrow(() -> new NotFoundException("Оборудование " + code + " не найдено"));
        apply(e, r);
        equipment.saveAndFlush(e);
        audit("UPDATE", "equipment", e.getId().longValue(), Map.of("code", code));
        return equipment(code);
    }

    private void apply(Equipment e, EquipmentRequest r) {
        e.setName(r.name());
        e.setLocation(r.location());
        e.setCommissionedAt(r.commissionedAt());
        e.setStatus(r.status() != null ? r.status() : (e.getStatus() != null ? e.getStatus() : "in_service"));
        if (r.parentCode() != null && !r.parentCode().isBlank()) {
            Equipment parent = equipment.findByCode(r.parentCode())
                    .orElseThrow(() -> new IllegalArgumentException("Родительское оборудование " + r.parentCode() + " не найдено"));
            if (parent.getId().equals(e.getId())) {
                throw new IllegalArgumentException("Оборудование не может быть родителем самого себя");
            }
            e.setParentId(parent.getId());
        } else {
            e.setParentId(null);
        }
    }

    // ---------------- parameters ----------------

    public List<ParameterDto> parameters() {
        return parameters.findAll().stream().map(ConfigurationService::dto)
                .sorted((a, b) -> Integer.compare(a.id(), b.id())).toList();
    }

    @Transactional
    public ParameterDto createParameter(ParameterRequest r) {
        if (r.code() == null || r.code().isBlank()) {
            throw new IllegalArgumentException("Не задан код параметра");
        }
        if (parameters.existsByCode(r.code())) {
            throw new ConflictException("Параметр " + r.code() + " уже существует");
        }
        Parameter p = new Parameter();
        p.setCode(r.code().trim());
        apply(p, r);
        p = parameters.saveAndFlush(p);
        audit("CREATE", "parameter", p.getId().longValue(), Map.of("code", p.getCode()));
        return dto(p);
    }

    @Transactional
    public ParameterDto updateParameter(String code, ParameterRequest r) {
        Parameter p = parameter(code);
        apply(p, r);
        parameters.saveAndFlush(p);
        audit("UPDATE", "parameter", p.getId().longValue(), Map.of("code", code));
        return dto(p);
    }

    private static void apply(Parameter p, ParameterRequest r) {
        p.setName(r.name());
        p.setUnit(r.unit() == null || r.unit().isBlank() ? null : r.unit());
        p.setKind(r.kind());
        p.setDataType(r.dataType() != null ? r.dataType() : (p.getDataType() != null ? p.getDataType() : "numeric"));
    }

    private static ParameterDto dto(Parameter p) {
        return new ParameterDto(p.getId(), p.getCode(), p.getName(), p.getUnit(), p.getKind(), p.getDataType());
    }

    // ---------------- type parameters ----------------

    public List<TypeParameterDto> typeParameters(String typeCode) {
        return queries.typeParameters(type(typeCode).getId());
    }

    @Transactional
    public List<TypeParameterDto> addTypeParameter(String typeCode, TypeParameterRequest r) {
        EquipmentType t = type(typeCode);
        Parameter p = parameter(r.parameterCode());
        TypeParameter.Key key = new TypeParameter.Key(t.getId(), p.getId());
        TypeParameter tp = typeParameters.findById(key).orElseGet(TypeParameter::new);
        tp.setTypeId(t.getId());
        tp.setParameterId(p.getId());
        tp.setIsRequired(Boolean.TRUE.equals(r.isRequired()));
        tp.setDisplayOrder(r.displayOrder());
        typeParameters.saveAndFlush(tp);
        for (Equipment e : equipment.findByTypeId(t.getId())) {
            ensureEquipmentParameter(e.getId(), p.getId());
        }
        audit("ADD_TYPE_PARAMETER", "equipment_type", t.getId().longValue(),
                Map.of("type", typeCode, "parameter", p.getCode()));
        return queries.typeParameters(t.getId());
    }

    @Transactional
    public void removeTypeParameter(String typeCode, String parameterCode) {
        EquipmentType t = type(typeCode);
        Parameter p = parameter(parameterCode);
        TypeParameter.Key key = new TypeParameter.Key(t.getId(), p.getId());
        if (!typeParameters.existsById(key)) {
            throw new NotFoundException("Параметр " + parameterCode + " не входит в шаблон типа " + typeCode);
        }
        typeParameters.deleteById(key);
        typeParameters.flush();
        audit("REMOVE_TYPE_PARAMETER", "equipment_type", t.getId().longValue(),
                Map.of("type", typeCode, "parameter", parameterCode));
    }

    // ---------------- passport values ----------------

    public List<PassportValueDto> passport(String equipmentCode) {
        Equipment e = equipment.findByCode(equipmentCode)
                .orElseThrow(() -> new NotFoundException("Оборудование " + equipmentCode + " не найдено"));
        return queries.passport(e.getId());
    }

    /** Closes the current value (valid_to = now) and inserts the new one with source 'manual'. */
    @Transactional
    public List<PassportValueDto> setPassportValue(String equipmentCode, String parameterCode, Object value) {
        Equipment e = equipment.findByCode(equipmentCode)
                .orElseThrow(() -> new NotFoundException("Оборудование " + equipmentCode + " не найдено"));
        Parameter p = parameter(parameterCode);
        if (value == null || (value instanceof String s && s.isBlank())) {
            throw new IllegalArgumentException("Не задано значение");
        }
        BigDecimal num = null;
        String text = null;
        if (value instanceof Number n) {
            num = new BigDecimal(n.toString());
        } else if (value instanceof Boolean b) {
            num = b ? BigDecimal.ONE : BigDecimal.ZERO;
        } else {
            String s = value.toString().trim();
            if ("numeric".equals(p.getDataType())) {
                try {
                    num = new BigDecimal(s.replace(',', '.'));
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("Параметр " + parameterCode + " числовой: '" + s + "'");
                }
            } else {
                text = s;
            }
        }
        EquipmentParameter ep = ensureEquipmentParameter(e.getId(), p.getId());
        Instant now = Instant.now();
        Map<String, Object> details = new HashMap<>();
        details.put("equipment", equipmentCode);
        details.put("parameter", parameterCode);
        for (ParameterValue old : values.findByEquipmentParameterIdAndValidToIsNull(ep.getId())) {
            details.put("old", old.getValueNum() != null ? old.getValueNum() : old.getValueText());
            if (old.getValidFrom() != null && !old.getValidFrom().isBefore(now)) {
                values.delete(old);
            } else {
                old.setValidTo(now);
                values.save(old);
            }
        }
        ParameterValue v = new ParameterValue();
        v.setEquipmentParameterId(ep.getId());
        v.setValueNum(num);
        v.setValueText(text);
        v.setValidFrom(now);
        v.setSource("manual");
        v = values.saveAndFlush(v);
        details.put("new", num != null ? num : text);
        audit("SET_PASSPORT_VALUE", "parameter_value", v.getId(), details);
        return queries.passport(e.getId());
    }

    // ---------------- helpers ----------------

    private EquipmentParameter ensureEquipmentParameter(int equipmentId, int parameterId) {
        return equipmentParameters.findByEquipmentIdAndParameterId(equipmentId, parameterId).orElseGet(() -> {
            EquipmentParameter ep = new EquipmentParameter();
            ep.setEquipmentId(equipmentId);
            ep.setParameterId(parameterId);
            ep.setIsActive(true);
            return equipmentParameters.saveAndFlush(ep);
        });
    }

    private EquipmentType type(String code) {
        if (code == null) {
            throw new IllegalArgumentException("Не задан тип оборудования");
        }
        return types.findByCode(code).orElseThrow(() -> new NotFoundException("Тип оборудования " + code + " не найден"));
    }

    private Parameter parameter(String code) {
        return parameters.findByCode(code).orElseThrow(() -> new NotFoundException("Параметр " + code + " не найден"));
    }

    private void audit(String action, String objectType, Long id, Map<String, Object> details) {
        AuditPublisher a = audit.getIfAvailable();
        if (a != null) {
            a.publish(action, objectType, id, details);
        }
    }
}
