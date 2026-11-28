package app.certeditor.auth;

import app.certeditor.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/** Injects the caller into controller methods; a method that takes an Actor requires one (401 otherwise). */
public class ActorResolver implements HandlerMethodArgumentResolver {
    @Override
    public boolean supportsParameter(MethodParameter p) { return p.getParameterType() == Actor.class; }

    @Override
    public Object resolveArgument(MethodParameter p, ModelAndViewContainer m, NativeWebRequest req, WebDataBinderFactory f) {
        Object a = req.getNativeRequest(HttpServletRequest.class).getAttribute(AuthFilter.ATTR);
        if (a == null) throw ApiException.unauthorized();
        return a;
    }
}
