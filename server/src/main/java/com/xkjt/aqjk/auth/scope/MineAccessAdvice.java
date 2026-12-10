package com.xkjt.aqjk.auth.scope;

import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.xkjt.aqjk.auth.AuditLog;
import com.xkjt.aqjk.auth.AuditLog.Level;

/** 越权要矿：403 + 不说矿存不存在的提示，记一条 ACCESS_DENIED 审计（谁、哪个 IP、哪个接口、要了什么、能看什么）。 */
@RestControllerAdvice
public class MineAccessAdvice {

    private final AuditLog audit;

    public MineAccessAdvice(AuditLog audit) {
        this.audit = audit;
    }

    @ExceptionHandler(MineAccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> denied(MineAccessDeniedException e, HttpServletRequest req) {
        String user = req.getUserPrincipal() == null ? null : req.getUserPrincipal().getName();
        String q = req.getQueryString();
        audit.web("ACCESS_DENIED", Level.WARN, user, req.getRemoteAddr(), req.getRequestURI() + (q == null ? "" : "?" + q), e.detail());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", "FORBIDDEN");
        m.put("message", e.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(m);
    }
}
