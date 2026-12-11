package org.example.projectCom.transport.configuration;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(SerialPortProperties.class)
public class SerialPortConfig {

}
