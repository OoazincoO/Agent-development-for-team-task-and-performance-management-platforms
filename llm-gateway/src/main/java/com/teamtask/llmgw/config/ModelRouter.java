package com.teamtask.llmgw.config;

import com.teamtask.llmgw.web.GatewayException;
import org.springframework.stereotype.Component;

@Component
public class ModelRouter {

    private final RuntimeSettings settings;

    public ModelRouter(RuntimeSettings settings) {
        this.settings = settings;
    }

    public RoutePlan resolve(String requestedModel, String feature) {
        RoutingDocument document = settings.document();
        FeatureRoute route = document.features().get(feature);
        if (route == null) {
            throw new GatewayException(400, "UNKNOWN_FEATURE", "未知功能 " + feature);
        }
        if (route.tier() == null) {
            throw new GatewayException(501, "FEATURE_NOT_IN_THIS_RELEASE", feature + " 不在本版网关范围");
        }
        String tierName = selectTier(requestedModel, route);
        TierDefinition primaryTier = document.tiers().get(tierName);
        RouteHop primary = new RouteHop(tierName, primaryTier.model(), primaryTier.thinking(), primaryTier.reasoningEffort());
        RouteHop fallback = fallback(document, route, primary);
        int maxTokens = route.maxTokens() == null ? 4096 : route.maxTokens();
        double temperature = route.temperature() == null ? 0 : route.temperature();
        return new RoutePlan(primary, fallback, route.repairLimit(), temperature, maxTokens, document.maxRetries(), settings.version());
    }

    private static String selectTier(String requestedModel, FeatureRoute route) {
        if (requestedModel == null || requestedModel.isBlank() || Models.FEATURE_DEFAULT.equals(requestedModel)) {
            return route.tier();
        }
        if (Models.CHAT.equals(requestedModel) || Models.REASONER.equals(requestedModel)) {
            return requestedModel;
        }
        throw new GatewayException(422, "MODEL_NOT_ALLOWED", "调用方只能使用逻辑模型 chat、reasoner 或 feature-default");
    }

    private static RouteHop fallback(RoutingDocument document, FeatureRoute route, RouteHop primary) {
        if (Models.REASONER.equals(primary.logicalModel())) {
            TierDefinition chat = document.tiers().get(Models.CHAT);
            return new RouteHop(Models.CHAT, chat.model(), false, null);
        }
        String model = route.fallbackModel() == null
                ? document.tiers().get(Models.REASONER).model()
                : route.fallbackModel();
        return new RouteHop(Models.REASONER, model, false, null);
    }
}
