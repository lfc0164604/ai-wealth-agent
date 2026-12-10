package com.bank.wealth.agent.skill;

import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.skill.repository.FileSystemSkillRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** 技能库定位：优先使用配置目录，其次按约定目录逐级查找，找不到时给出明确的修复提示。 */
public final class SkillLibraries {

    private SkillLibraries() {}

    public static AgentSkillRepository open(String configuredDir) {
        List<Path> candidates = new ArrayList<>();
        if (configuredDir != null && !configuredDir.isBlank()) {
            candidates.add(Path.of(configuredDir));
        }
        candidates.add(Path.of("skills"));
        candidates.add(Path.of("../skills"));
        candidates.add(Path.of("../ai-wealth-agent/skills"));
        for (Path p : candidates) {
            if (Files.isDirectory(p) && hasSkill(p)) {
                return new FileSystemSkillRepository(p, false, "wealth-skills");
            }
        }
        throw new IllegalStateException("未找到技能库目录，请通过 wealth.agent.skill-dir 指定（目录下每个技能一个子目录，"
                + "内含 SKILL.md）。已查找: " + candidates);
    }

    private static boolean hasSkill(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (Stream<Path> sub = Files.list(dir)) {
            return sub.anyMatch(s -> Files.isRegularFile(s.resolve("SKILL.md")));
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** 技能清单，供运维接口展示当前加载了哪些技能。 */
    public static List<String> names(AgentSkillRepository repo) {
        return repo == null ? List.of() : repo.getAllSkillNames();
    }
}
