package ru.electroshop.monitoring.common.messages;

import java.util.List;

/** Topic tests.results (test -> processing). */
public record TestResultsMessage(Integer protocolId, String equipmentId, String testTypeCode,
                                 List<Result> results, List<Condition> conditions) {
    public record Result(String parameterCode, Double value, String unit) {
    }

    public record Condition(String parameterCode, Double value) {
    }
}
