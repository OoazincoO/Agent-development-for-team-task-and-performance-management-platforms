package com.teamtask.aiassistant.gateway;

import com.teamtask.aiassistant.gateway.GatewayTypes.GatewayCompletion;
import com.teamtask.aiassistant.gateway.GatewayTypes.ModelRequest;
import com.teamtask.aiassistant.gateway.GatewayTypes.RepairRequest;
import com.teamtask.aiassistant.gateway.GatewayTypes.StreamListener;

public interface LlmGatewayClient {

    GatewayCompletion stream(ModelRequest request, StreamListener listener);

    GatewayCompletion repair(RepairRequest request);
}
