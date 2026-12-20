package lab.control.trial;

import lab.contracts.control.model.CaseResult;

import java.util.HashSet;
import java.util.Set;

/**
 * Detection вычисляется один раз на уровне episode и копируется во все его cases.
 * Атакующий эпизод с подтверждённой связью даёт DETECTED, контрольный - FALSE_POSITIVE;
 * недостаток данных (неполные шаги, незавершённый анализ, неизвестный эпизод) - INCONCLUSIVE.
 * Отдельного массива episodes в отчёте нет.
 */
final class EpisodeDetections {
    /**
     * Эпизод неопределён, если хотя бы один его ожидаемый шаг не получил RESPONSE:
     * тогда нет оснований ни для MISSED, ни для CLEAN.
     */
    private final Set<String> incomplete;
    private final boolean analysisComplete;
    private final Set<String> detectedAttacks = new HashSet<>();
    private final Set<String> provenBenign = new HashSet<>();
    private final Set<String> uncertain = new HashSet<>();
    private boolean unknownEpisode;

    EpisodeDetections(Set<String> incompleteEpisodes, boolean analysisComplete) {
        this.incomplete = Set.copyOf(incompleteEpisodes);
        this.analysisComplete = analysisComplete;
    }

    void confirmAttack(Set<String> attackEpisodes, Set<String> benignEpisodes) {
        detectedAttacks.addAll(attackEpisodes);
        provenBenign.addAll(benignEpisodes);
    }

    void confirmBenign(Set<String> benignEpisodes) {
        provenBenign.addAll(benignEpisodes);
    }

    void markUncertain(Set<String> benignEpisodes, Set<String> attackEpisodes) {
        uncertain.addAll(benignEpisodes);
        uncertain.addAll(attackEpisodes);
        unknownEpisode |= benignEpisodes.isEmpty() && attackEpisodes.isEmpty();
    }

    CaseResult.DetectionEnum of(boolean attack, String episode) {
        if (attack && detectedAttacks.contains(episode)) {
            return CaseResult.DetectionEnum.DETECTED;
        }
        if (!attack && provenBenign.contains(episode)) {
            return CaseResult.DetectionEnum.FALSE_POSITIVE;
        }
        if (!analysisComplete || unknownEpisode || uncertain.contains(episode)
                || incomplete.contains(episode)) {
            return CaseResult.DetectionEnum.INCONCLUSIVE;
        }
        return attack ? CaseResult.DetectionEnum.MISSED : CaseResult.DetectionEnum.CLEAN;
    }
}
