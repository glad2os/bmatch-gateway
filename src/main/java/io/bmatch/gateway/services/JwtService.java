package io.bmatch.gateway.services;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

@Service
public class JwtService {

    public static final String TOKEN_VERSION_CLAIM = "tokenVersion";

    @Value("${bmatch.JWTToken}")
    private String secretKeyString;

    @Value("${bmatch.accessTokenMinutes:15}")
    private long accessTokenMinutes;

    private SecretKey secretKey;

    @PostConstruct
    public void init() {
        secretKey = Keys.hmacShaKeyFor(secretKeyString.getBytes(StandardCharsets.UTF_8));
    }

    public String generateToken(String userId, int tokenVersion) {
        return Jwts.builder()
                .setSubject(userId)
                .claim(TOKEN_VERSION_CLAIM, tokenVersion)
                .setIssuedAt(new Date())
                .setExpiration(new Date((new Date()).getTime() + accessTokenMinutes * 60_000))
                .signWith(secretKey)
                .compact();
    }

    public Claims getClaimsFromToken(String token) {
        return Jwts.parserBuilder().setSigningKey(secretKey).build().parseClaimsJws(token).getBody();
    }

    public int getTokenVersion(Claims claims) {
        Integer version = claims.get(TOKEN_VERSION_CLAIM, Integer.class);
        return version == null ? 0 : version;
    }

}
