package com.adx.platform;

import com.adx.platform.PlatformAuthInterceptor.SessionUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;

@Controller
public class AuthController {
    private final JdbcTemplate jdbc;

    public AuthController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/")
    public String landing(HttpServletRequest request, Model model) {
        model.addAttribute("currentUser", request.getSession().getAttribute("platformUser"));
        model.addAttribute("memberCount", jdbc.queryForObject(
                "SELECT COUNT(*) FROM members WHERE status='APPROVED'", Integer.class));
        model.addAttribute("campaignCount", jdbc.queryForObject(
                "SELECT COUNT(*) FROM campaigns WHERE status='RUNNING'", Integer.class));
        model.addAttribute("eventCount", jdbc.queryForObject(
                "SELECT COUNT(*) FROM ad_events", Integer.class));
        model.addAttribute("mediaCount", jdbc.queryForObject(
                "SELECT COUNT(*) FROM members WHERE member_type='MEDIA' AND status='APPROVED'",
                Integer.class));
        return "landing";
    }

    @GetMapping("/login")
    public String loginPage(@RequestParam(required = false) String next, Model model) {
        model.addAttribute("next", next == null ? "" : next);
        return "login";
    }

    @PostMapping("/login")
    public String login(@RequestParam String username, @RequestParam String password,
                        @RequestParam(required = false) String next,
                        HttpSession session, Model model) {
        List<LoginRow> users = jdbc.query("""
                SELECT u.id,u.username,u.password_hash,u.display_name,u.role,
                       m.external_ref,m.name AS member_name
                FROM platform_users u LEFT JOIN members m ON m.id=u.member_id
                WHERE u.username=?
                """, (rs, i) -> new LoginRow(rs.getLong("id"), rs.getString("username"),
                rs.getString("password_hash"), rs.getString("display_name"),
                rs.getString("role"), rs.getString("external_ref"),
                rs.getString("member_name")), username.trim());
        if (users.isEmpty() || !Passwords.matches(password, users.getFirst().passwordHash())) {
            model.addAttribute("error", "账号或密码不正确");
            model.addAttribute("next", next == null ? "" : next);
            return "login";
        }
        LoginRow row = users.getFirst();
        session.setAttribute("platformUser", new SessionUser(row.id(), row.username(),
                row.displayName(), row.role(), row.memberRef(), row.memberName()));
        if (next != null && next.startsWith("/")) {
            return "redirect:" + next;
        }
        return switch (row.role()) {
            case "ADMIN" -> "redirect:/admin";
            case "ADVERTISER" -> "redirect:/advertiser";
            case "PUBLISHER" -> "redirect:/publisher";
            default -> "redirect:/";
        };
    }

    @PostMapping("/logout")
    public String logout(HttpSession session) {
        session.removeAttribute("platformUser");
        return "redirect:/";
    }

    private record LoginRow(long id, String username, String passwordHash, String displayName,
                            String role, String memberRef, String memberName) {
    }
}
