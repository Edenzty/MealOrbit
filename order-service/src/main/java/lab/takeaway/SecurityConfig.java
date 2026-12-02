package lab.takeaway;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class SecurityConfig {
  @Bean
  UserDetailsService users(JdbcTemplate db) {
    return username -> {
      var rows = db.queryForList("SELECT * FROM accounts WHERE username=?", username);
      if (rows.isEmpty()) throw new UsernameNotFoundException("account_not_found");
      var row = rows.get(0);
      return new AccountUser(
          username,
          (String) row.get("PASSWORD_HASH"),
          ((Number) row.get("SHOP_ID")).longValue(),
          (String) row.get("ROLE"),
          ((Number) row.get("ENABLED")).intValue() == 1);
    };
  }

  @Bean
  BCryptPasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }

  @Bean
  SecurityFilterChain security(HttpSecurity http) throws Exception {
    // Mutations require a same-origin custom header; no session cookie or form authentication.
    http.csrf(csrf -> csrf.disable())
        .sessionManagement(
            s ->
                s.sessionCreationPolicy(
                    org.springframework.security.config.http.SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        "/",
                        "/index.html",
                        "/app.js",
                        "/style.css",
                        "/ui.js",
                        "/lab.html",
                        "/lab.js",
                        "/lab.css",
                        "/customer.html",
                        "/customer.js",
                        "/customer.css",
                        "/integrations.html",
                        "/integrations.js",
                        "/integrations.css",
                        "/favicon.ico",
                        "/ws/merchant")
                    .permitAll()
                    .requestMatchers(
                        HttpMethod.GET,
                        "/assets/**",
                        "/menu-assets.js",
                        "/brand.css",
                        "/review-brand.css")
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/public/**")
                    .permitAll()
                    .requestMatchers("/api/customer/**")
                    .hasRole("CUSTOMER")
                    .requestMatchers("/api/merchant/**")
                    .hasAnyRole("MANAGER", "STAFF", "VIEWER")
                    .anyRequest()
                    .authenticated())
        .httpBasic(Customizer.withDefaults())
        .addFilterAfter(new LocalBoundary(), BasicAuthenticationFilter.class);
    return http.build();
  }

  static class LocalBoundary extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest r, HttpServletResponse p, FilterChain chain)
        throws ServletException, IOException {
      boolean write =
          !r.getMethod().equals("GET")
              && !r.getMethod().equals("HEAD")
              && !r.getMethod().equals("OPTIONS");
      String host = r.getServerName();
      String origin = r.getHeader("Origin"),
          expected =
              r.getScheme()
                  + "://"
                  + host
                  + ((r.getServerPort() == 80 || r.getServerPort() == 443)
                      ? ""
                      : ":" + r.getServerPort());
      if (!(host.equals("127.0.0.1") || host.equals("localhost"))
          || (write
              && (!"1".equals(r.getHeader("X-Takeaway-Local"))
                  || (origin != null && !origin.equals(expected))))) {
        p.sendError(403);
        return;
      }
      p.setHeader(
          "Content-Security-Policy",
          "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob:;"
              + " frame-ancestors 'none'");
      p.setHeader("Cache-Control", "no-store");
      p.setCharacterEncoding("UTF-8");
      chain.doFilter(r, p);
    }
  }
}
