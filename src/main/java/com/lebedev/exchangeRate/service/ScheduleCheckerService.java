package com.lebedev.exchangeRate.service;

import com.lebedev.exchangeRate.entity.Chat;
import com.lebedev.exchangeRate.entity.ChatExchangePair;
import com.lebedev.exchangeRate.entity.ExchangePair;
import com.lebedev.exchangeRate.repository.HistoryRatesRepository;
import com.lebedev.exchangeRate.service.exchangeProvider.ExchangeRatesService;
import com.lebedev.exchangeRate.service.telegramBot.TelegramMessageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Service
@Slf4j
public class ScheduleCheckerService {

    private final TelegramMessageService messageService;
    private final ExchangeRatesService currencyService;
    private final HistoryRatesRepository historyRatesRepository;
    private final SubscriptionService subscriptionService;

    public ScheduleCheckerService(TelegramMessageService messageService,
                                  ExchangeRatesService currencyService,
                                  HistoryRatesRepository historyRatesRepository,
                                  SubscriptionService subscriptionService) {
        this.messageService = messageService;
        this.currencyService = currencyService;
        this.historyRatesRepository = historyRatesRepository;
        this.subscriptionService = subscriptionService;
    }

    @Scheduled(cron = "${exchangeCheckCron}", zone = "${cronTimeZone}")
    public void checkCurrencyChangesHourly() {
        Map<ExchangePair, List<ChatExchangePair>> pairToChatsMap = subscriptionService.getAllExchangePairsWithChatsGrouped();
        for (Map.Entry<ExchangePair, List<ChatExchangePair>> pairToChatsEntity : pairToChatsMap.entrySet()) {
            try {
                checkCurrencyPair(pairToChatsEntity);
            } catch (Exception e) {
                log.error("Failed to check exchange rate for {} to {} pair",
                        pairToChatsEntity.getKey().getBaseCurrency(),
                        pairToChatsEntity.getKey().getTargetCurrency(), e);
            }
        }
    }

    private void checkCurrencyPair(Map.Entry<ExchangePair, List<ChatExchangePair>> pairToChatsEntity) {
        ExchangePair pair = pairToChatsEntity.getKey();
        String baseCurrency = pair.getBaseCurrency().getCurrencyCode();
        String targetCurrency = pair.getTargetCurrency().getCurrencyCode();

        String exchangeRate = currencyService.getExchangeRate(baseCurrency, targetCurrency);
        log.info("Scheduled request fired, {} to {} : {}", baseCurrency, targetCurrency, exchangeRate);

        BigDecimal delta = compareWithPreviousRate(baseCurrency, targetCurrency, exchangeRate);
        // Notify only when currency changes
        if (delta.signum() != 0) {
            String status = getRateStatus(delta);
            String message = String.format("New rate for %s to %s is %s. " +
                    "Exchange rate is %s", baseCurrency, targetCurrency, exchangeRate, status);
            notifySubscribers(pairToChatsEntity.getValue(), delta, message);
        }
        historyRatesRepository.saveExchangeRate(baseCurrency, targetCurrency, exchangeRate);
    }

    private void notifySubscribers(List<ChatExchangePair> chatExchangePairs, BigDecimal delta, String message) {
        for (ChatExchangePair chatExchangePair : chatExchangePairs) {
            Chat chat = chatExchangePair.getChat();
            BigDecimal threshold = chatExchangePair.getThreshold();
            // Notify when change exceeds threshold
            if (delta.abs().compareTo(threshold) >= 0) {
                messageService.sendMessage(chat.getChatId().toString(), message);
            }
        }
    }

    private BigDecimal compareWithPreviousRate(String base, String target, String currentRate) {
        String previousRate = historyRatesRepository.getPreviousChangeRate(base, target);
        if (previousRate == null || currentRate == null) {
            return BigDecimal.ZERO;
        }

        BigDecimal previous = new BigDecimal(previousRate);
        BigDecimal current = new BigDecimal(currentRate);
        return previous.subtract(current);
    }

    private String getRateStatus(BigDecimal compared) {
        if (compared.signum() < 0) {
            return "rising \uD83D\uDCC8";
        } else if (compared.signum() > 0) {
            return "going down \uD83D\uDCC9";
        } else {
            return "same";
        }
    }
}
