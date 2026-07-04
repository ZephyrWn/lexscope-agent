package com.enterprise.iqk.domain.query;

import lombok.Data;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.List;

@Data
public class CourseQuery {

    @ToolParam(required = false, description = "课程要求的学历：0-无，1-初中，2-高中，3-大专，4-本科以上")
    private Integer edu;

    @ToolParam(required = false, description = "课程类型，包括编程、设计、自媒体等")
    private String type;

    @ToolParam(required = false, description = "需要排序的字段集合")
    private List<Sort> sorts;

    @Data
    public static class Sort {
        @ToolParam(required = false, description = "需要排序的字段，例如 price 价格或 duration 天数")
        private String field;

        @ToolParam(required = false, description = "是否升序排列，true 为升序，false 为降序")
        private Boolean isAsc;
    }
}
