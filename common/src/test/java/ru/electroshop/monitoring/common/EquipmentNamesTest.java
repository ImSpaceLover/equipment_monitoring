package ru.electroshop.monitoring.common;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.common.model.EquipmentNames;
import ru.electroshop.monitoring.common.model.Units;

import static org.assertj.core.api.Assertions.assertThat;

class EquipmentNamesTest {
    @Test
    void codesAreShownWithCyrillicPrefix() {
        assertThat(EquipmentNames.display("TSN-1")).isEqualTo("ТСН-1");
        assertThat(EquipmentNames.display("TSN-2")).isEqualTo("ТСН-2");
        assertThat(EquipmentNames.display("T-10")).isEqualTo("T-10");
        assertThat(EquipmentNames.display(null)).isNull();
    }

    @Test
    void codesInsideTextAreReplaced() {
        assertThat(EquipmentNames.displayText("Нет данных от АСУ ТП по TSN-2 (Эмулятор) более 9 с"))
                .isEqualTo("Нет данных от АСУ ТП по ТСН-2 (Эмулятор) более 9 с");
        assertThat(EquipmentNames.displayText("ns=2;s=TSN1.TopOil, TSN-1 / TSN-2"))
                .isEqualTo("ns=2;s=TSN1.TopOil, ТСН-1 / ТСН-2");
        assertThat(EquipmentNames.displayText("XTSN-1 TSNX")).isEqualTo("XTSN-1 TSNX");
        assertThat(EquipmentNames.displayText(null)).isNull();
    }

    @Test
    void unitsAreShownInRussian() {
        assertThat(Units.display("degC")).isEqualTo("°C");
        assertThat(Units.display("MOhm")).isEqualTo("МОм");
        assertThat(Units.display("%")).isEqualTo("%");
        assertThat(Units.display(null)).isNull();
    }
}
