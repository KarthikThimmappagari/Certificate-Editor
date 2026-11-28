package app.certeditor.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** The React app handles its own routes; deep links such as /v/ABC or /w/1/templates load index.html. */
@Controller
public class SpaController {
    @GetMapping({"/", "/login", "/signup", "/forgot-password", "/reset-password", "/onboarding", "/invite/{token}", "/v/{code}", "/s/{token}",
            "/w/**", "/account"})
    public String index() {
        return "forward:/index.html";
    }
}
