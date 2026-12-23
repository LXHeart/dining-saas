package com.dining.saas.module.dish.dto;

/** Values observed by the committing catalog transaction. */
public record SoldOutResult(Long dishId, Integer soldOut, Integer status) {}
