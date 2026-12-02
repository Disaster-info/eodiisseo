package com.disasterinfo.eodiisseo.demo;

import com.disasterinfo.eodiisseo.area.repository.AreaRepository;
import com.disasterinfo.eodiisseo.auth.config.AssignedSecurity;
import com.disasterinfo.eodiisseo.auth.exception.ApiErrors;
import com.disasterinfo.eodiisseo.auth.repository.AuthRepository;
import com.disasterinfo.eodiisseo.auth.security.TokenService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringJUnitWebConfig(DemoDisasterHttpTest.Config.class)
@ActiveProfiles("demo")
@TestPropertySource(properties="JWT_SECRET=demo-fixture-only-0123456789abcdef")
class DemoDisasterHttpTest {
    private static final String OPS="/api/v1/ops/demo-disasters";
    private static final String ACTIVE="/api/v1/demo-disasters/active";
    private static final String REQUEST="{\"type\":\"EARTHQUAKE\",\"regionCode\":\"41150\"}";

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({AssignedSecurity.class,ApiErrors.class,DemoDisasterController.class,DemoDisasterService.class,
            com.disasterinfo.eodiisseo.common.exception.GlobalExceptionHandler.class})
    static class Config {
        @Bean AuthRepository authRepository() { return mock(AuthRepository.class); }
        @Bean AreaRepository areaRepository() { return mock(AreaRepository.class); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
    }

    @Autowired WebApplicationContext context;
    @Autowired AuthRepository auth;
    @Autowired AreaRepository areas;
    @Autowired TokenService tokens;
    @Autowired ObjectMapper json;

    private String bearer(String role) {
        UUID member=UUID.randomUUID(),session=UUID.randomUUID();
        when(auth.findUsableSession(session,member)).thenReturn(Map.of());
        when(auth.listCurrentRoles(member)).thenReturn(List.of(Map.of("role",role)));
        return "Bearer "+tokens.issue(member,session,Instant.now().plusSeconds(120));
    }

    @Test void realMvcAdviceAndSecurityKeepExistingContract() throws Exception {
        var http=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        var member=bearer("MEMBER");
        var ops=bearer("OPS");
        http.perform(get(ACTIVE)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        http.perform(post(OPS).contentType("application/json").content(REQUEST))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        http.perform(post(OPS).header("Authorization",member).contentType("application/json").content(REQUEST))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        http.perform(post(OPS).header("Authorization",ops).contentType("application/json").content(REQUEST))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        when(areas.region("41150")).thenReturn(Map.of("name","district fixture"));
        var created=http.perform(post(OPS).header("Authorization",ops).contentType("application/json").content(REQUEST))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.test").value(true)).andReturn();
        String id=json.readTree(created.getResponse().getContentAsString()).path("demoId").asText();
        http.perform(get(ACTIVE).header("Authorization",member)).andExpect(status().isOk()).andExpect(jsonPath("$.active.demoId").value(id));
        http.perform(post(OPS).header("Authorization",ops).contentType("application/json").content(REQUEST))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DEMO_DISASTER_ALREADY_ACTIVE"));
        http.perform(delete(OPS+"/"+UUID.randomUUID()).header("Authorization",ops))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DEMO_DISASTER_NOT_FOUND"));
        http.perform(delete(OPS+"/"+id).header("Authorization",member)).andExpect(status().isForbidden());
        http.perform(delete(OPS+"/"+id).header("Authorization",ops)).andExpect(status().isNoContent());
        http.perform(get(ACTIVE).header("Authorization",member)).andExpect(status().isOk()).andExpect(jsonPath("$.active").doesNotExist());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"", "prod", "production", "test"})
    void disabledProfilesStillStartGroupService(String blockingProfile) {
        try(var app=new org.springframework.context.annotation.AnnotationConfigApplicationContext()){
            if(!blockingProfile.isEmpty()) app.getEnvironment().setActiveProfiles("demo",blockingProfile);
            app.registerBean(java.time.Clock.class,java.time.Clock::systemUTC);
            app.registerBean(com.disasterinfo.eodiisseo.group.repository.GroupRepository.class,
                    ()->mock(com.disasterinfo.eodiisseo.group.repository.GroupRepository.class));
            app.register(DemoDisasterController.class,DemoDisasterService.class,
                    com.disasterinfo.eodiisseo.group.service.GroupService.class);
            app.refresh();
            if(!"test".equals(blockingProfile))
                org.junit.jupiter.api.Assertions.assertNotNull(app.getBean(com.disasterinfo.eodiisseo.group.service.GroupService.class));
            org.junit.jupiter.api.Assertions.assertTrue(app.getBeansOfType(DemoDisasterService.class).isEmpty());
            org.junit.jupiter.api.Assertions.assertTrue(app.getBeansOfType(DemoDisasterController.class).isEmpty());
        }
    }
}
