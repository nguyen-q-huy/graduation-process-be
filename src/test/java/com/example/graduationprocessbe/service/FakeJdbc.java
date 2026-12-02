package com.example.graduationprocessbe.service;

import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** JdbcTemplate giả lập theo đoạn SQL: quy tắc đăng ký trước được ưu tiên. Mặc định: list rỗng, count 0, update 1. */
final class FakeJdbc {
    record Call(String method, String sql, List<Object> params) {}
    private record Rule(String fragment, Function<List<Object>, Object> fn) {}

    final JdbcTemplate jdbc;
    final List<Call> calls = new ArrayList<>();
    private final List<Rule> rules = new ArrayList<>();

    FakeJdbc() {
        jdbc = Mockito.mock(JdbcTemplate.class, inv -> {
            String name = inv.getMethod().getName();
            Object[] args = inv.getArguments();
            if (args.length == 0 || !(args[0] instanceof String sql)) return null;
            List<Object> params = new ArrayList<>();
            for (int i = 1; i < args.length; i++) if (!(args[i] instanceof Class)) params.add(args[i]);
            calls.add(new Call(name, sql, params));
            for (Rule r : rules) if (sql.contains(r.fragment)) return r.fn.apply(params);
            return switch (name) {
                case "queryForList" -> List.of();
                case "queryForObject" -> 0;
                case "update" -> 1;
                default -> null;
            };
        });
    }

    FakeJdbc on(String fragment, Object result) {
        rules.add(new Rule(fragment, p -> result));
        return this;
    }

    FakeJdbc before(String fragment, Object result) {
        rules.add(0, new Rule(fragment, p -> result));
        return this;
    }

    FakeJdbc on(String fragment, Function<List<Object>, Object> fn) {
        rules.add(new Rule(fragment, fn));
        return this;
    }

    long count(String fragment) {
        return calls.stream().filter(c -> c.sql().contains(fragment)).count();
    }

    Call last(String fragment) {
        Call found = null;
        for (Call c : calls) if (c.sql().contains(fragment)) found = c;
        return found;
    }

    static Map<String, Object> row(Object... kv) {
        var map = new HashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) map.put((String) kv[i], kv[i + 1]);
        return map;
    }
}
