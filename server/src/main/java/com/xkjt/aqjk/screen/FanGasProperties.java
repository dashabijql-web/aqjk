package com.xkjt.aqjk.screen;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 仅配置经现场确认的关联和复核线。空配置不查日表。 */
@ConfigurationProperties("aqjk.review.fan-gas")
public record FanGasProperties(List<Link> links) {
    public record Link(String mine, String fan, String fanAddress, String gas, String gasAddress,
            LocalDateTime confirmedFrom, double rise) {}

    public FanGasProperties {
        links = links == null ? List.of() : List.copyOf(links);
        var pairs = new HashSet<List<String>>();
        for (var link : links) {
            if (link.mine() == null || !link.mine().matches("[0-9]{12}") || link.fan() == null || link.gas() == null
                    || !link.fan().startsWith(link.mine()) || !link.gas().startsWith(link.mine()) || link.fan().equals(link.gas())
                    || link.fanAddress() == null || link.fanAddress().isBlank() || link.gasAddress() == null || link.gasAddress().isBlank()
                    || link.confirmedFrom() == null || !(link.rise() > 0 && link.rise() <= 100)
                    || !pairs.add(List.of(link.fan(), link.gas())))
                throw new IllegalArgumentException("局扇与甲烷的确认关系无效或重复");
        }
    }
}
