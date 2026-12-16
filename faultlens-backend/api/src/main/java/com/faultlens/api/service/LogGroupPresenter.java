package com.faultlens.api.service;

import com.faultlens.api.mapper.ApiDtoMapper;
import com.faultlens.common.dto.LogGroupDto;
import com.faultlens.processor.model.LogGroup;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

/** Log groups as the API shows them, with the current names of the people on them. */
@Component
@RequiredArgsConstructor
public class LogGroupPresenter {
    private final ApiDtoMapper mapper;
    private final AccountNames accountNames;

    public LogGroupDto present(LogGroup group) {
        return present(group, names(List.of(group)));
    }

    public Page<LogGroupDto> present(Page<LogGroup> groups) {
        AccountNames.Names names = names(groups.getContent());
        return groups.map(group -> present(group, names));
    }

    private AccountNames.Names names(List<LogGroup> groups) {
        return accountNames.of(groups.stream()
                .flatMap(group -> Stream.of(group.getAssigneeUserId(), group.getResolvedByUserId()))
                .toList());
    }

    private LogGroupDto present(LogGroup group, AccountNames.Names names) {
        LogGroupDto dto = mapper.toLogGroupDto(group);
        dto.setAssignee(names.show(group.getAssigneeUserId(), group.getAssignee()));
        dto.setAssigneeDeleted(names.isDeleted(group.getAssigneeUserId(), group.getAssignee()));
        dto.setResolvedBy(names.show(group.getResolvedByUserId(), group.getResolvedBy()));
        dto.setResolvedByDeleted(names.isDeleted(group.getResolvedByUserId(), group.getResolvedBy()));
        return dto;
    }
}
