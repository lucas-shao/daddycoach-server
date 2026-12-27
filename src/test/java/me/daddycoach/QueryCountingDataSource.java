package me.daddycoach;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

final class QueryCountingDataSource extends DelegatingDataSource {
  private static final AtomicInteger COUNT = new AtomicInteger();
  private static volatile boolean enabled;

  QueryCountingDataSource(DataSource target) {
    super(target);
  }

  static void reset() {
    COUNT.set(0);
  }

  static int count() {
    return COUNT.get();
  }

  static void enable() {
    enabled = true;
    reset();
  }

  static void disable() {
    enabled = false;
  }

  @Override
  public Connection getConnection() throws java.sql.SQLException {
    return wrap(super.getConnection());
  }

  @Override
  public Connection getConnection(String username, String password) throws java.sql.SQLException {
    return wrap(super.getConnection(username, password));
  }

  private static Connection wrap(Connection connection) {
    return (Connection) Proxy.newProxyInstance(
        Connection.class.getClassLoader(),
        new Class<?>[] {Connection.class},
        new ConnectionHandler(connection));
  }

  private static void bump() {
    if (enabled) {
      COUNT.incrementAndGet();
    }
  }

  private record ConnectionHandler(Connection delegate) implements InvocationHandler {
    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
      Object result = method.invoke(delegate, args);
      if (result instanceof Statement statement) {
        return wrapStatement(statement);
      }
      return result;
    }
  }

  private static Object wrapStatement(Statement statement) {
    Class<?> type = statement instanceof CallableStatement
        ? CallableStatement.class
        : statement instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
    return Proxy.newProxyInstance(
        type.getClassLoader(),
        new Class<?>[] {type},
        (proxy, method, args) -> {
          String name = method.getName();
          if (name.startsWith("execute")) {
            bump();
          }
          return method.invoke(statement, args);
        });
  }
}
