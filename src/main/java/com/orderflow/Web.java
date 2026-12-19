package com.orderflow;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.*;

@Configuration
class Web implements WebMvcConfigurer {
  public void addCorsMappings(CorsRegistry registry) {
    registry
        .addMapping("/**")
        .allowedOrigins("http://127.0.0.1:18200")
        .allowedMethods("GET", "POST");
  }
}
