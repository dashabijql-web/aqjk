package com.xkjt.aqjk.oracle;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.sql.DataSource;

/** 测试用的假 JDBC（动态代理）：把连接上发生的事按顺序记进 log，查询结果由 responder 给。 */
final class FakeJdbc {

    interface Responder {
        List<Object[]> respond(String sql) throws SQLException;
    }

    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    volatile Responder responder = sql -> List.of();

    DataSource dataSource() {
        return proxy(DataSource.class, (p, m, a) -> switch (m.getName()) {
            case "getConnection" -> {
                log.add("borrow");
                yield connection();
            }
            default -> dflt(m.getReturnType());
        });
    }

    private Connection connection() {
        return proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
            case "createStatement" -> statement();
            case "prepareStatement" -> {
                log.add("prepare:" + a[0]);
                yield prepared((String) a[0]);
            }
            case "rollback" -> {
                log.add("rollback");
                yield null;
            }
            case "close" -> {
                log.add("close");
                yield null;
            }
            default -> dflt(m.getReturnType());
        });
    }

    private Statement statement() {
        return proxy(Statement.class, (p, m, a) -> switch (m.getName()) {
            case "setQueryTimeout" -> {
                log.add("timeout:" + a[0]);
                yield null;
            }
            case "execute" -> {
                log.add("exec:" + a[0]);
                yield false;
            }
            default -> dflt(m.getReturnType());
        });
    }

    private PreparedStatement prepared(String sql) {
        return proxy(PreparedStatement.class, (p, m, a) -> switch (m.getName()) {
            case "setQueryTimeout" -> {
                log.add("timeout:" + a[0]);
                yield null;
            }
            case "setMaxRows" -> {
                log.add("maxRows:" + a[0]);
                yield null;
            }
            case "setString", "setLong" -> {
                log.add("bind:" + a[1]);
                yield null;
            }
            case "executeQuery" -> {
                log.add("query");
                yield resultSet(responder.respond(sql));
            }
            default -> dflt(m.getReturnType());
        });
    }

    private ResultSet resultSet(List<Object[]> rows) {
        int[] i = { -1 };
        return proxy(ResultSet.class, (p, m, a) -> switch (m.getName()) {
            case "next" -> ++i[0] < rows.size();
            case "getString" -> {
                Object v = rows.get(i[0])[(Integer) a[0] - 1];
                yield v == null ? null : v.toString();
            }
            case "getLong" -> ((Number) rows.get(i[0])[(Integer) a[0] - 1]).longValue();
            default -> dflt(m.getReturnType());
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler h) {
        return (T) Proxy.newProxyInstance(FakeJdbc.class.getClassLoader(), new Class<?>[] { type }, (p, m, a) -> {
            if (m.getDeclaringClass() == Object.class) {
                return switch (m.getName()) {
                    case "hashCode" -> System.identityHashCode(p);
                    case "equals" -> p == a[0];
                    default -> type.getSimpleName() + "@fake";
                };
            }
            try {
                return h.invoke(p, m, a);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    private static Object dflt(Class<?> t) {
        if (t == boolean.class) return false;
        if (t == int.class || t == long.class || t == short.class || t == byte.class) return 0;
        if (t == double.class || t == float.class) return 0.0;
        return null;
    }
}
