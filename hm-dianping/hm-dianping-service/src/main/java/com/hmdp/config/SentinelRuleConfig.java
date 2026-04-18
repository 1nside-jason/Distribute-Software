package com.hmdp.config;

import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class SentinelRuleConfig {

    @PostConstruct
    public void initRules() {
        initFlowRules();
        initDegradeRules();
    }

    private void initFlowRules() {
        // 秒杀接口限流：QPS 不超过 10
        FlowRule seckillRule = new FlowRule();
        seckillRule.setResource("seckillVoucher");
        seckillRule.setGrade(RuleConstant.FLOW_GRADE_QPS);
        seckillRule.setCount(10);

        // 通用接口限流：QPS 不超过 50
        FlowRule commonRule = new FlowRule();
        commonRule.setResource("queryShop");
        commonRule.setGrade(RuleConstant.FLOW_GRADE_QPS);
        commonRule.setCount(50);

        FlowRuleManager.loadRules(List.of(seckillRule, commonRule));
    }

    private void initDegradeRules() {
        // 慢调用熔断：响应时间超过 500ms 且比例超过 50% 则熔断 10s
        DegradeRule degradeRule = new DegradeRule();
        degradeRule.setResource("seckillVoucher");
        degradeRule.setGrade(RuleConstant.DEGRADE_GRADE_RT);
        degradeRule.setCount(500);
        degradeRule.setSlowRatioThreshold(0.5);
        degradeRule.setMinRequestAmount(5);
        degradeRule.setStatIntervalMs(1000);
        degradeRule.setTimeWindow(10);

        DegradeRuleManager.loadRules(List.of(degradeRule));
    }
}
